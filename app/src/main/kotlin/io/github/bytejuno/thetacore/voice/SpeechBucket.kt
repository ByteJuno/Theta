package io.github.bytejuno.thetacore.voice

import android.content.Context
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.SecretCipher
import io.github.bytejuno.thetacore.storage.androidSecretCipher
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal const val DEFAULT_OSS_REGION = "cn-hangzhou"
internal const val DEFAULT_OSS_PREFIX = "theta-voice"

internal data class OssTarget(val bucket: String, val region: String, val prefix: String, val international: Boolean) {
    val host get() = "$bucket.oss-$region.aliyuncs.com"
    val directory get() = "$host/$prefix"
    val api get() = if (international) "https://dashscope-intl.aliyuncs.com/api/v1" else "https://dashscope.aliyuncs.com/api/v1"
    fun validate() {
        require(bucket.matches(Regex("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]")))
        require(region.matches(Regex("[a-z]{2}-[a-z0-9]{2,24}(-[a-z0-9]{1,12})?")))
        require(prefix.length in 1..160 && prefix.split('/').all { it.matches(Regex("[a-zA-Z0-9_-]{1,64}")) })
    }
}

internal class OssKeys(val id: String, val secret: String, val sts: String, val dash: String) {
    fun validate() {
        require(id.matches(Regex("(STS\\.)?[A-Za-z0-9]{8,128}")))
        require(listOf(secret, dash).all { it.length in 8..4096 && it.all { c -> c in '!'..'~' } })
        require(sts.length <= 8192 && sts.all { it in '!'..'~' })
        require(!id.startsWith("STS.") || sts.isNotBlank())
    }
}

internal data class OssInfo(val target: OssTarget, val revision: String, val pending: Int)
internal class OssRecord(val info: OssInfo, val keys: OssKeys, val pending: List<String>)

/** The encrypted journal is committed before PUT. A single owner serializes editing and cleanup. */
internal class SpeechBucket(private val file: File, private val cipher: SecretCipher) {
    private val mutex = Mutex()
    companion object {
        @Volatile private var instance: SpeechBucket? = null
        fun forApp(context: Context): SpeechBucket = instance ?: synchronized(this) {
            instance ?: SpeechBucket(File(context.applicationContext.noBackupFilesDir, "voice-oss.enc"),
                androidSecretCipher("theta.voice.oss.v1", "theta-voice-oss-v1")).also { instance = it }
        }
    }

    private fun read(): OssRecord? {
        if (!file.exists()) return null
        require(file.length() in 1..131072L)
        val data = JSONObject(String(cipher.decrypt(file.readBytes()), Charsets.UTF_8))
        val target = OssTarget(data.getString("bucket"), data.getString("region"), data.getString("prefix"), data.getBoolean("intl"))
        val keys = OssKeys(data.getString("id"), data.getString("secret"), data.getString("sts"), data.getString("dash"))
        target.validate()
        keys.validate()
        val ids = data.getJSONArray("pending")
        val pending = List(ids.length()) { UUID.fromString(ids.getString(it)).toString() }
        return OssRecord(OssInfo(target, data.getString("revision"), pending.size), keys, pending)
    }

    private fun write(info: OssInfo, keys: OssKeys, pending: List<String>) {
        val target = info.target
        val data = JSONObject().put("bucket", target.bucket).put("region", target.region)
            .put("prefix", target.prefix).put("intl", target.international).put("revision", info.revision)
            .put("id", keys.id).put("secret", keys.secret).put("sts", keys.sts).put("dash", keys.dash)
            .put("pending", JSONArray(pending))
        val encrypted = cipher.encrypt(data.toString().toByteArray())
        val tmp = File.createTempFile("voice-oss-", ".tmp", file.parentFile!!)
        try {
            FileOutputStream(tmp).use { it.write(encrypted); it.fd.sync() }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }

    suspend fun info() = mutex.withLock { read()?.info }
    suspend fun save(previous: OssInfo?, target: OssTarget, replacement: OssKeys?) = mutex.withLock {
        val old = read()
        check(old?.info == previous)
        target.validate()
        if (old != null && old.pending.isNotEmpty() && old.info.target != target) throw VoiceFailure(R.string.oss_pending_error)
        val keys = replacement ?: requireNotNull(old?.takeIf { it.info.target == target }?.keys)
        keys.validate()
        val next = OssInfo(target, UUID.randomUUID().toString(), old?.pending?.size ?: 0)
        write(next, keys, old?.pending.orEmpty())
        next
    }

    suspend fun clear(previous: OssInfo) = mutex.withLock {
        check(read()?.info == previous)
        if (previous.pending != 0) throw VoiceFailure(R.string.oss_pending_error)
        check(file.delete())
    }

    suspend fun retry(api: OssFileApi): Int = mutex.withLock {
        val old = read() ?: return@withLock 0
        val left = old.pending.toMutableList()
        for (id in old.pending.take(12)) {
            if (!api.remove(old, id)) break
            left.remove(id)
            write(old.info, old.keys, left)
        }
        left.size
    }

    suspend fun transcribe(expected: OssInfo, parts: List<ByteArray>, api: OssFileApi): String = mutex.withLock {
        val old = read()?.takeIf { it.info == expected } ?: throw VoiceFailure(R.string.voice_settings_changed)
        if (old.pending.isNotEmpty()) throw VoiceFailure(R.string.oss_pending_error)
        val id = UUID.randomUUID().toString()
        write(old.info, old.keys, listOf(id))
        var confirmed = false
        try {
            api.process(old, id, parts) { confirmed = true }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                // A timed-out upload can finish after DELETE. Keep that entry for another pass.
                if (api.remove(old, id) && confirmed) write(old.info, old.keys, emptyList())
            }
        }
    }
}
