package io.github.bytejuno.thetacore.voice

import android.content.Context
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.SecretCipher
import io.github.bytejuno.thetacore.storage.androidSecretCipher
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal enum class VoiceEngineMode { SYSTEM, OPENAI_COMPATIBLE }

internal data class OpenAiVoiceConfig(
    val asrEngine: VoiceEngineMode = VoiceEngineMode.SYSTEM,
    val ttsEngine: VoiceEngineMode = VoiceEngineMode.SYSTEM,
    val baseUrl: String = "https://api.openai.com/v1",
    val asrModel: String = "whisper-1",
    val asrLanguage: String = "",
    val ttsModel: String = "tts-1",
    val ttsVoice: String = "alloy",
    val noAuth: Boolean = false,
) {
    val remote: Boolean get() = asrEngine == VoiceEngineMode.OPENAI_COMPATIBLE || ttsEngine == VoiceEngineMode.OPENAI_COMPATIBLE

    fun normalized(): OpenAiVoiceConfig {
        val raw = baseUrl.trim()
        val url = raw.toHttpUrlOrNull() ?: throw VoiceFailure(R.string.voice_invalid_config)
        if (!raw.startsWith("${url.scheme}://", ignoreCase = true) ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null ||
            raw.any { it.isWhitespace() || it == '\\' } || raw.length > 2048 ||
            listOf(asrModel, ttsModel, ttsVoice).any { it.isBlank() || it.length > 256 || it.any(Char::isISOControl) } ||
            (asrLanguage.isNotBlank() && !asrLanguage.trim().matches(Regex("[a-zA-Z]{2,3}(-[a-zA-Z]{2,4})?")))) {
            throw VoiceFailure(R.string.voice_invalid_config)
        }
        return copy(baseUrl = url.toString().trimEnd('/'), asrModel = asrModel.trim(),
            asrLanguage = asrLanguage.trim(), ttsModel = ttsModel.trim(), ttsVoice = ttsVoice.trim())
    }
}

/** Deliberately carries no original exception, response body, endpoint or credentials. */
internal class VoiceFailure(val resource: Int) : IOException("Voice operation failed")

internal class VoiceCredentials(val config: OpenAiVoiceConfig, private val key: String) {
    fun token(): String {
        if (config.noAuth) return ""
        if (key.isBlank()) throw VoiceFailure(R.string.voice_key_required)
        return key
    }
}

internal data class VoiceConfigState(
    val config: OpenAiVoiceConfig = OpenAiVoiceConfig(),
    val hasKey: Boolean = false,
    val loaded: Boolean = false,
    val error: Int? = null,
    val revision: Long = 0,
)

/** Independent encrypted atomic record; the original two-byte DataStore is never touched. */
internal class OpenAiVoiceConfigStore(private val directory: File, private val cipher: SecretCipher) {
    private val file = File(directory, "voice-openai.bin")
    private val mutableState = MutableStateFlow(VoiceConfigState())
    val state = mutableState.asStateFlow()

    @Synchronized fun refresh() {
        try {
            val (config, key) = read()
            mutableState.value = VoiceConfigState(config, key.isNotEmpty(), loaded = true, revision = mutableState.value.revision)
        } catch (_: Exception) {
            mutableState.value = VoiceConfigState(loaded = true, error = R.string.voice_config_failed)
        }
    }

    @Synchronized fun credentials(): VoiceCredentials {
        val (config, key) = read()
        return VoiceCredentials(config, key)
    }

    /** null retains the saved key; an empty value explicitly clears it. */
    @Synchronized fun save(value: OpenAiVoiceConfig, replacementKey: String? = null) {
        val config = value.normalized()
        val (previous, savedKey) = read()
        if (replacementKey == null && savedKey.isNotEmpty() && !config.noAuth && previous.baseUrl != config.baseUrl)
            throw VoiceFailure(R.string.voice_endpoint_key_changed)
        val key = if (config.noAuth) "" else replacementKey ?: savedKey
        if (key.length > 8192 || key.any { it.code !in 33..126 }) throw VoiceFailure(R.string.voice_invalid_config)
        val plain = JSONObject().put("version", 1).put("asrEngine", config.asrEngine.name)
            .put("ttsEngine", config.ttsEngine.name).put("baseUrl", config.baseUrl)
            .put("asrModel", config.asrModel).put("asrLanguage", config.asrLanguage)
            .put("ttsModel", config.ttsModel).put("ttsVoice", config.ttsVoice)
            .put("noAuth", config.noAuth).put("apiKey", key).toString().toByteArray(Charsets.UTF_8)
        try {
            val encrypted = cipher.encrypt(plain)
            directory.mkdirs()
            val temporary = File.createTempFile("voice-config-", ".tmp", directory)
            try {
                temporary.outputStream().use { it.write(encrypted); it.fd.sync() }
                Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally { temporary.delete() }
            mutableState.value = VoiceConfigState(config, key.isNotEmpty(), loaded = true, revision = mutableState.value.revision + 1)
        } catch (_: Exception) { throw VoiceFailure(R.string.voice_config_failed) }
        finally { plain.fill(0) }
    }

    private fun read(): Pair<OpenAiVoiceConfig, String> {
        if (!file.exists()) return OpenAiVoiceConfig() to ""
        try {
            if (file.length() > 32768) throw IOException()
            val plain = cipher.decrypt(file.readBytes())
            try {
                val json = JSONObject(plain.toString(Charsets.UTF_8))
                check(json.getInt("version") == 1)
                val config = OpenAiVoiceConfig(VoiceEngineMode.valueOf(json.getString("asrEngine")),
                    VoiceEngineMode.valueOf(json.getString("ttsEngine")), json.getString("baseUrl"),
                    json.getString("asrModel"), json.getString("asrLanguage"), json.getString("ttsModel"),
                    json.getString("ttsVoice"), json.getBoolean("noAuth")).normalized()
                return config to json.getString("apiKey")
            } finally { plain.fill(0) }
        } catch (_: Exception) { throw VoiceFailure(R.string.voice_config_failed) }
    }

    companion object {
        private val stores = mutableMapOf<File, OpenAiVoiceConfigStore>()
        @Synchronized fun forContext(context: Context): OpenAiVoiceConfigStore {
            val directory = context.applicationContext.noBackupFilesDir.absoluteFile
            return stores.getOrPut(directory) { OpenAiVoiceConfigStore(directory,
                androidSecretCipher("theta.voice.openai", "theta.voice.openai.v1")) }
        }
    }
}
