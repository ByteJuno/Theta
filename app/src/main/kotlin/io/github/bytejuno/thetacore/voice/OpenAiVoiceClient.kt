package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.transport.SharedHttpClient
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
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

internal class OpenAiVoiceClient(private val client: OkHttpClient = SharedHttpClient.instance) {
    suspend fun transcribe(credentials: VoiceCredentials, wav: ByteArray): String {
        val config = credentials.config.normalized()
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", config.asrModel).addFormDataPart("response_format", "json")
            .apply { if (config.asrLanguage.isNotEmpty()) addFormDataPart("language", config.asrLanguage) }.build()
        val response = exchange(config.baseUrl + "/audio/transcriptions", credentials.token(), body, 1024 * 1024)
        val text = response.bytes.toString(Charsets.UTF_8)
        return try {
            if (response.contentType?.substringBefore(';')?.trim()?.equals("text/plain", true) == true) text.trim()
            else {
                val value = JSONObject(text).get("text")
                if (value !is String) throw IOException()
                value.trim()
            }
        } catch (_: Exception) { throw VoiceFailure(R.string.voice_remote_failed) }
    }

    suspend fun speech(credentials: VoiceCredentials, text: String, rate: Float): ByteArray {
        require(text.isNotBlank() && text.length <= MAX_TTS_CHARS && rate.isFinite())
        val config = credentials.config.normalized()
        val body = JSONObject().put("model", config.ttsModel).put("input", text).put("voice", config.ttsVoice)
            .put("response_format", "mp3").put("speed", rate.coerceIn(0.25f, 4f).toDouble()).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val bytes = exchange(config.baseUrl + "/audio/speech", credentials.token(), body, MAX_TTS_AUDIO_BYTES).bytes
        if (bytes.isEmpty()) throw VoiceFailure(R.string.voice_remote_failed)
        return bytes
    }

    private class Payload(val bytes: ByteArray, val contentType: String?)

    private suspend fun exchange(url: String, token: String, body: RequestBody, limit: Int): Payload =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).post(body)
                .apply { if (token.isNotEmpty()) header("Authorization", "Bearer $token") }.build()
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
