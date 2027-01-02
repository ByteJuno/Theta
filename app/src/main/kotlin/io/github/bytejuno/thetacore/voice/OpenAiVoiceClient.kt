package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.transport.SharedHttpClient
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

internal const val MAX_TTS_CHARS = 4000
internal const val MAX_TTS_AUDIO_BYTES = 16 * 1024 * 1024

internal class OpenAiVoiceClient(client: OkHttpClient = SharedHttpClient.instance) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()

    suspend fun transcribe(credentials: VoiceCredentials, wav: ByteArray): String {
        val config = credentials.config.normalized()
        if (config.inputChatProtocol) {
            val token = credentials.token()
            val body = parse { config.recognitionBody(wav).jsonBody() }
            val response = exchange(config.baseUrl + "/chat/completions", token, body, 1024 * 1024)
            return parse { recognitionText(JSONObject(response.bytes.toString(Charsets.UTF_8))) }
        }
        val deepSeek = config.asrEngine == VoiceEngineMode.DEEPSEEK
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .apply {
                if (!deepSeek) {
                    addFormDataPart("model", config.asrModel)
                    addFormDataPart("response_format", "json")
                    if (config.recognitionContext.isNotEmpty()) addFormDataPart("prompt", config.recognitionContext)
                    if (config.asrLanguage.isNotEmpty()) addFormDataPart("language", config.asrLanguage)
                }
            }.build()
        val path = if (deepSeek) "/tools/asr" else "/audio/transcriptions"
        val response = exchange(config.baseUrl + path, credentials.token(), body, 1024 * 1024)
        val text = response.bytes.toString(Charsets.UTF_8)
        return try {
            if (!deepSeek && response.contentType?.substringBefore(';')?.trim()?.equals("text/plain", true) == true) text.trim()
            else {
                val value = JSONObject(text).also { require(it.isNull("error")) }.get("text")
                if (value !is String) throw IOException()
                value.trim()
            }
        } catch (_: Exception) { throw VoiceFailure(R.string.voice_remote_failed) }
    }

    suspend fun speech(credentials: VoiceCredentials, text: String, rate: Float): ByteArray {
        require(text.isNotBlank() && text.length <= MAX_TTS_CHARS && rate.isFinite())
        val config = credentials.config.normalized()
        val body = config.speechBody(text, rate).jsonBody()
        val google = config.ttsEngine == VoiceEngineMode.GEMINI
        val limit = when (config.ttsEngine) {
            VoiceEngineMode.MINIMAX -> MAX_TTS_AUDIO_BYTES * 2 + 65536
            VoiceEngineMode.GEMINI -> MAX_TTS_AUDIO_BYTES * 4 / 3 + 65536
            VoiceEngineMode.MIMO, VoiceEngineMode.QWEN_FLASH,
            VoiceEngineMode.DOUBAO_TTS, VoiceEngineMode.DOUBAO_TTS_V3 -> MAX_TTS_AUDIO_BYTES * 2
            else -> MAX_TTS_AUDIO_BYTES
        }
        val response = exchange(config.baseUrl + config.speechPath, credentials.token(), body, limit, google, config.takeIf { it.ttsEngine.pcmReading })
        return parse { config.decodeSpeech(response.bytes) }
    }

    suspend fun voices(credentials: VoiceCredentials): ReadingVoiceCatalog {
        val config = credentials.config.normalized()
        if (!config.ttsEngine.hasReadingCatalog) return ReadingVoiceCatalog(builtInVoices(config))
        val token = credentials.token()
        return withTimeoutOrNull(20_000) {
            if (config.ttsEngine == VoiceEngineMode.GEMINI) {
                geminiVoices(config, token)
            } else {
                val body = JSONObject().put("voice_type", "all").jsonBody()
                val response = exchange(config.baseUrl + "/get_voice", token, body, CATALOG_RESPONSE_BYTES)
                parse { decodeMiniMaxCatalog(response.bytes) }
            }
        } ?: throw VoiceFailure(R.string.voice_remote_failed)
    }

    private suspend fun geminiVoices(config: OpenAiVoiceConfig, token: String): ReadingVoiceCatalog {
        val endpoint = (config.baseUrl + "/voices").toHttpUrl()
        val voices = linkedMapOf<String, ReadingVoice>()
        val visited = hashSetOf<String>()
        var cursor: String? = null
        repeat(10) {
            val url = endpoint.newBuilder().addQueryParameter("page_size", "100").apply {
                if (config.legacyGemini) addQueryParameter("type", "prebuilt")
                cursor?.let { addQueryParameter("page_token", it) }
            }.build()
            val response = exchange(url.toString(), token, null, CATALOG_RESPONSE_BYTES, google = true)
            val page = parse { decodeGeminiCatalogPage(response.bytes, config.legacyGemini) }
            for (voice in page.voices) {
                if (voice.id in voices) continue
                if (voices.size == MAX_READING_CATALOG_VOICES) return ReadingVoiceCatalog(voices.values.toList(), partial = true)
                voices[voice.id] = voice
            }
            val next = page.nextToken ?: return ReadingVoiceCatalog(voices.values.toList())
            if (voices.size == MAX_READING_CATALOG_VOICES || !visited.add(next)) {
                return ReadingVoiceCatalog(voices.values.toList(), partial = true)
            }
            cursor = next
        }
        return ReadingVoiceCatalog(voices.values.toList(), partial = true)
    }

    private fun JSONObject.jsonBody() = toString().toRequestBody("application/json; charset=utf-8".toMediaType())

    private suspend fun <T> parse(block: () -> T) = withContext(Dispatchers.Default) {
        try { block() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: VoiceFailure) { throw failure }
        catch (_: Exception) { throw VoiceFailure(R.string.voice_remote_failed) }
    }

    private class Payload(val bytes: ByteArray, val contentType: String?)

    private suspend fun exchange(url: String, token: String, body: RequestBody?, limit: Int,
        google: Boolean = false, pcm: OpenAiVoiceConfig? = null): Payload =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).apply {
                if (body != null) post(body)
                if (pcm != null) pcmHeaders(pcm, token)
                else if (token.isNotEmpty()) {
                    if (google) header("x-goog-api-key", token) else header("Authorization", "Bearer $token")
                }
            }.build()
            val call = client.newCall(request)
            call.timeout().timeout(90, TimeUnit.SECONDS)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(VoiceFailure(R.string.voice_remote_failed))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val payload = response.use {
                            if (!it.isSuccessful) throw VoiceFailure(when (it.code) {
                                401, 403 -> R.string.voice_auth_failed
                                else -> R.string.voice_remote_failed
                            })
                            val source = it.body
                            if (source.contentLength() > limit) throw VoiceFailure(R.string.voice_remote_failed)
                            if (pcm != null) {
                                val audio = pcm.readPcm(source, limit)
                                return@use Payload(audio, "audio/wav")
                            }
                            val bytes = ByteArrayOutputStream()
                            source.byteStream().use { input ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    if (bytes.size() + count > limit) throw VoiceFailure(R.string.voice_remote_failed)
                                    bytes.write(buffer, 0, count)
                                }
                            }
                            Payload(bytes.toByteArray(), source.contentType()?.toString())
                        }
                        continuation.resume(payload)
                    } catch (e: Exception) {
                        continuation.resumeWithException(if (e is VoiceFailure) e else VoiceFailure(R.string.voice_remote_failed))
                    }
                }
            })
        }
}

private const val CATALOG_RESPONSE_BYTES = 2 * 1024 * 1024
