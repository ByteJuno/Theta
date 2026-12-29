package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONObject

private const val ALGORITHM = "OSS4-HMAC-SHA256"
private const val PAYLOAD = "UNSIGNED-PAYLOAD"
private val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
private fun ByteArray.hex() = joinToString("") { "%02x".format(Locale.ROOT, it) }
private fun ByteArray.hmac(text: String) = Mac.getInstance("HmacSHA256").run {
    init(SecretKeySpec(this@hmac, "HmacSHA256"))
    doFinal(text.toByteArray())
}

/** Only the generated object in the configured bucket is addressable. */
internal class OssObject(record: OssRecord, objectId: String, now: Instant) {
    private val target = record.info.target.also { it.validate() }
    private val keys = record.keys.also { it.validate() }
    private val path = "/" + target.prefix + "/" + UUID.fromString(objectId) + ".wav"
    private val origin = "https://" + target.host + path
    private val time = timestamp.format(now)
    private val day = time.take(8)
    private val scope = "$day/" + target.region + "/oss/aliyun_v4_request"
    private val credential = keys.id + "/" + scope

    private fun sign(method: String, query: String, headers: Map<String, String>): String {
        val canonical = buildString {
            appendLine(method)
            appendLine("/" + target.bucket + path)
            appendLine(query)
            headers.toSortedMap().forEach { (key, value) -> appendLine("$key:$value") }
            appendLine()
            appendLine("host")
            append(PAYLOAD)
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()).hex()
        val key = ("aliyun_v4" + keys.secret).toByteArray().hmac(day).hmac(target.region).hmac("oss").hmac("aliyun_v4_request")
        return key.hmac("$ALGORITHM\n$time\n$scope\n$hash").hex()
    }

    fun modify(wav: RequestBody?): Request {
        val method = if (wav == null) "DELETE" else "PUT"
        val headers = mutableMapOf("host" to target.host, "x-oss-date" to time, "x-oss-content-sha256" to PAYLOAD)
        if (wav != null) {
            headers["content-type"] = "audio/wav"
            headers["x-oss-object-acl"] = "private"
            headers["x-oss-forbid-overwrite"] = "true"
        }
        if (keys.sts.isNotEmpty()) headers["x-oss-security-token"] = keys.sts
        return Request.Builder().url(origin).method(method, wav).apply {
            headers.forEach { (k, v) -> header(k, v) }
            header("Authorization", "$ALGORITHM Credential=$credential,AdditionalHeaders=host,Signature=" + sign(method, "", headers))
        }.build()
    }

    fun readLink(): String {
        val params = sortedMapOf("x-oss-credential" to credential, "x-oss-date" to time,
            "x-oss-signature-version" to ALGORITHM, "x-oss-additional-headers" to "host", "x-oss-expires" to "900")
        if (keys.sts.isNotEmpty()) params["x-oss-security-token"] = keys.sts
        val query = params.entries.joinToString("&") { (key, value) ->
            key + "=" + java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~")
        }
        return "$origin?$query&x-oss-signature=" + sign("GET", query, mapOf("host" to target.host))
    }
}

internal class RecordingBody(private val parts: List<ByteArray>) : RequestBody() {
    init {
        require(parts.size in 1..MAX_FILE_MINUTES)
        require(parts.all { it.size in 2..MAX_VOICE_PCM_BYTES && it.size % 2 == 0 })
    }
    private val size = parts.sumOf { it.size }
    override fun contentType() = "audio/wav".toMediaType()
    override fun isOneShot() = true
    override fun contentLength() = size + 44L
    override fun writeTo(sink: BufferedSink) {
        val header = ByteBuffer.wrap(pcmToWav(ByteArray(0))).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(4, size + 36).putInt(40, size)
        sink.write(header.array())
        parts.forEach { sink.write(it) }
    }
}

private val fileClient by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(90, TimeUnit.SECONDS).build()
}

private suspend fun requestFile(request: Request): String = suspendCancellableCoroutine { result ->
    val call = fileClient.newCall(request)
    result.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            result.resumeWithException(VoiceFailure(R.string.voice_remote_failed))
        }
        override fun onResponse(call: Call, response: Response) {
            try {
                val data = response.use {
                    if (!it.isSuccessful) throw VoiceFailure(if (it.code == 401 || it.code == 403)
                        R.string.voice_auth_failed else R.string.voice_remote_failed)
                    val source = it.body.source()
                    require(!source.request(4_194_305L))
                    source.readUtf8()
                }
                result.resume(data)
            } catch (failure: Exception) {
                result.resumeWithException(failure as? VoiceFailure ?: VoiceFailure(R.string.voice_remote_failed))
            }
        }
    })
}

internal class OssFileApi(
    private val send: suspend (Request) -> String = ::requestFile,
    private val pause: suspend () -> Unit = { delay(2000) },
) {
    suspend fun remove(record: OssRecord, id: String): Boolean = try {
        withTimeoutOrNull(10_000) {
            send(OssObject(record, id, Instant.now()).modify(null))
            true
        } ?: false
    } catch (cancel: CancellationException) { throw cancel }
    catch (_: Exception) { false }

    suspend fun process(record: OssRecord, id: String, parts: List<ByteArray>, uploaded: () -> Unit): String =
        withTimeoutOrNull(12 * 60_000L) {
            val api = record.info.target.api
            send(OssObject(record, id, Instant.now()).modify(RecordingBody(parts)))
            uploaded()
            val link = OssObject(record, id, Instant.now()).readLink()
            val input = JSONObject().put("file_url", link)
            val json = JSONObject().put("model", "qwen3-asr-flash-filetrans").put("input", input)
                .put("parameters", JSONObject().put("enable_itn", true))
            fun auth(path: String) = Request.Builder().url(api + path).header("Authorization", "Bearer " + record.keys.dash)
            val submit = auth("/services/audio/asr/transcription").header("X-DashScope-Async", "enable")
                .post(json.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
            val task = JSONObject(send(submit)).getJSONObject("output").getString("task_id")
            require(task.matches(Regex("[A-Za-z0-9_-]{1,160}")))
            repeat(360) {
                pause()
                val status = JSONObject(send(auth("/tasks/$task").build())).getJSONObject("output")
                when (status.getString("task_status")) {
                    "PENDING", "RUNNING" -> Unit
                    "SUCCEEDED" -> {
                        val url = status.getJSONObject("result").getString("transcription_url").toHttpUrl()
                        require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
                        require(url.host.matches(Regex("[a-z0-9-]+[.]oss-[a-z0-9-]+[.]aliyuncs[.]com")))
                        require(url.port == if (url.isHttps) 443 else 80)
                        val target = url.newBuilder().scheme("https").port(443).build()
                        val payload = JSONObject(send(Request.Builder().url(target).build())).getJSONArray("transcripts")
                        val words = (0 until payload.length()).joinToString("\n") { payload.getJSONObject(it).get("text") as String }.trim()
                        if (words.isEmpty()) throw VoiceFailure(R.string.voice_no_speech)
                        if (words.length > 32_000) throw VoiceFailure(R.string.voice_draft_full)
                        return@withTimeoutOrNull words
                    }
                    else -> throw VoiceFailure(R.string.voice_remote_failed)
                }
            }
            null
        } ?: throw VoiceFailure(R.string.oss_timeout)
}
