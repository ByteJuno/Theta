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

internal enum class VoiceEngineMode { SYSTEM, OPENAI_COMPATIBLE, MINIMAX, GEMINI, QWEN_FLASH, MIMO, QWEN_REALTIME, DOUBAO_REALTIME, DEEPSEEK, DOUBAO_TTS, DOUBAO_TTS_V3 }
internal enum class VoiceService(val modes: List<VoiceEngineMode>) {
    INPUT(listOf(VoiceEngineMode.SYSTEM, VoiceEngineMode.OPENAI_COMPATIBLE, VoiceEngineMode.QWEN_FLASH, VoiceEngineMode.MIMO,
        VoiceEngineMode.QWEN_REALTIME, VoiceEngineMode.DOUBAO_REALTIME, VoiceEngineMode.DEEPSEEK)),
    READING(listOf(VoiceEngineMode.SYSTEM, VoiceEngineMode.OPENAI_COMPATIBLE, VoiceEngineMode.MINIMAX, VoiceEngineMode.GEMINI,
        VoiceEngineMode.QWEN_FLASH, VoiceEngineMode.MIMO, VoiceEngineMode.DOUBAO_TTS, VoiceEngineMode.DOUBAO_TTS_V3,
        VoiceEngineMode.DEEPSEEK)),
}

internal data class OpenAiVoiceConfig(
    val asrEngine: VoiceEngineMode = VoiceEngineMode.SYSTEM,
    val ttsEngine: VoiceEngineMode = VoiceEngineMode.SYSTEM,
    val baseUrl: String = "https://api.openai.com/v1",
    val asrModel: String = "whisper-1",
    val asrLanguage: String = "",
    val ttsModel: String = "tts-1",
    val ttsVoice: String = "alloy",
    val noAuth: Boolean = false,
    val style: String = "",
    val recognitionContext: String = "",
    val normalizeNumbers: Boolean = false,
    val stopOnSilence: Boolean = false,
    val reviewTranscript: Boolean = false,
    val assistantSilenceMs: Int = 0,
    val autoProofread: Boolean = false,
) {
    val pauseSendMs: Int
        get() = if (asrEngine.realtime && !reviewTranscript && assistantSilenceMs in assistantPauseOptions)
            assistantSilenceMs else 0

    fun engine(service: VoiceService): VoiceEngineMode = if (service == VoiceService.INPUT) asrEngine else ttsEngine

    fun withEngine(service: VoiceService, mode: VoiceEngineMode): OpenAiVoiceConfig =
        if (service == VoiceService.INPUT) copy(asrEngine = mode) else copy(ttsEngine = mode)

    fun normalized(): OpenAiVoiceConfig {
        if (asrEngine !in VoiceService.INPUT.modes || ttsEngine !in VoiceService.READING.modes ||
            recognitionContext.length > 1000 || recognitionContext.any { it.isISOControl() && it != '\n' } ||
            (asrEngine == VoiceEngineMode.MIMO && asrLanguage.trim() !in listOf("", "zh", "en")) ||
            style.length > 500 || style.any { it.isISOControl() && it != '\n' } ||
            (ttsEngine == VoiceEngineMode.DOUBAO_TTS_V3 && !ttsVoice.trim().matches(Regex("[a-zA-Z0-9_-]{1,256}"))) ||
            (ttsEngine == VoiceEngineMode.DOUBAO_TTS && !ttsModel.trim().matches(Regex("[a-zA-Z0-9._-]{1,160}"))) ||
            (ttsEngine == VoiceEngineMode.GEMINI && !ttsModel.trim().matches(Regex("[A-Za-z0-9._-]{1,160}"))))
            throw VoiceFailure(R.string.voice_invalid_config)
        val raw = baseUrl.trim()
        val url = raw.toHttpUrlOrNull() ?: throw VoiceFailure(R.string.voice_invalid_config)
        if (asrEngine.realtime && url.scheme != "https") throw VoiceFailure(R.string.voice_invalid_config)
        if (!raw.startsWith("${url.scheme}://", ignoreCase = true) ||
            url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null ||
            raw.any { it.isWhitespace() || it == '\\' } || raw.length > 2048 ||
            listOf(asrModel, ttsModel, ttsVoice).any { it.isBlank() || it.length > 256 || it.any(Char::isISOControl) } ||
            (asrLanguage.isNotBlank() && !asrLanguage.trim().matches(Regex("[a-zA-Z]{2,3}(-[a-zA-Z]{2,4})?")))) {
            throw VoiceFailure(R.string.voice_invalid_config)
        }
        return copy(autoProofread = autoProofread && asrEngine != VoiceEngineMode.SYSTEM,
            assistantSilenceMs = pauseSendMs, baseUrl = url.toString().trimEnd('/'), asrModel = asrModel.trim(),
            asrLanguage = asrLanguage.trim(), ttsModel = ttsModel.trim(), ttsVoice = ttsVoice.trim(), style = style.trim(),
            recognitionContext = recognitionContext.trim())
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

internal data class VoiceServiceState(
    val config: OpenAiVoiceConfig = OpenAiVoiceConfig(),
    val hasKey: Boolean = false,
    val revision: Long = 0,
)

internal data class VoiceConfigState(
    val input: VoiceServiceState = VoiceServiceState(),
    val reading: VoiceServiceState = VoiceServiceState(),
    val loaded: Boolean = false,
    val error: Int? = null,
    val readingProfiles: Map<VoiceEngineMode, VoiceServiceState> = emptyMap(),
    val inputProfiles: Map<VoiceEngineMode, VoiceServiceState> = emptyMap(),
) {
    operator fun get(service: VoiceService): VoiceServiceState = if (service == VoiceService.INPUT) input else reading
}

/** Two independent service profiles share an encrypted, atomically replaced file. */
internal class OpenAiVoiceConfigStore(private val directory: File, private val cipher: SecretCipher) {
    private val file = File(directory, "voice-openai.bin")
    private val mutableState = MutableStateFlow(VoiceConfigState())
    val state = mutableState.asStateFlow()

    private class Profile(val config: OpenAiVoiceConfig = OpenAiVoiceConfig(), val key: String = "") {
        fun publicState(revision: Long) = VoiceServiceState(config, key.isNotEmpty(), revision)
    }
    private class Services(val input: Profile = Profile(), val reading: Profile = Profile(),
        val profiles: Map<VoiceEngineMode, Profile> = emptyMap(),
        val inputs: Map<VoiceEngineMode, Profile> = emptyMap()) {
        operator fun get(service: VoiceService): Profile = if (service == VoiceService.INPUT) input else reading
        fun lookup(service: VoiceService, engine: VoiceEngineMode): Profile {
            val active = get(service)
            if (active.config.engine(service) == engine) return active
            if (service == VoiceService.INPUT && engine == VoiceEngineMode.OPENAI_COMPATIBLE &&
                input.config.asrEngine == VoiceEngineMode.SYSTEM && engine !in inputs) return input
            return (if (service == VoiceService.INPUT) inputs else profiles)[engine] ?: Profile()
        }
        fun set(service: VoiceService, profile: Profile): Services {
            if (service == VoiceService.INPUT) {
                val old = input.config.asrEngine
                val archived = when {
                    old == VoiceEngineMode.SYSTEM && profile.config.asrEngine == old -> inputs
                    old != VoiceEngineMode.SYSTEM -> inputs + (old to input)
                    VoiceEngineMode.OPENAI_COMPATIBLE in inputs ||
                        (input.key.isEmpty() && input.config == OpenAiVoiceConfig()) -> inputs
                    else -> inputs + (VoiceEngineMode.OPENAI_COMPATIBLE to
                        Profile(input.config.copy(asrEngine = VoiceEngineMode.OPENAI_COMPATIBLE), input.key))
                }
                return Services(profile, reading, profiles, archived - profile.config.asrEngine)
            }
            val archived = profiles + (reading.config.ttsEngine to reading)
            return Services(input, profile, archived - profile.config.ttsEngine - VoiceEngineMode.SYSTEM, inputs)
        }
    }

    @Synchronized fun refresh() {
        val previous = state.value
        try {
            publish(read(), previous.input.revision, previous.reading.revision)
        } catch (_: VoiceFailure) {
            mutableState.value = previous.copy(loaded = true, error = R.string.voice_config_failed)
        }
    }

    @Synchronized fun credentials(service: VoiceService, expectedRevision: Long? = null): VoiceCredentials {
        checkRevision(service, expectedRevision)
        val profile = read()[service]
        return VoiceCredentials(profile.config, profile.key)
    }

    @Synchronized fun fileCredentials(profile: VoiceServiceState): VoiceCredentials {
        checkRevision(VoiceService.INPUT, profile.revision)
        if (profile !in state.value.fileInputs()) throw VoiceFailure(R.string.voice_settings_changed)
        val stored = read().lookup(VoiceService.INPUT, profile.config.asrEngine)
        if (stored.config != profile.config) throw VoiceFailure(R.string.voice_settings_changed)
        return VoiceCredentials(stored.config, stored.key)
    }

    /** null retains only this service's key; an empty value explicitly clears it. */
    @Synchronized fun save(service: VoiceService, value: OpenAiVoiceConfig, replacementKey: String? = null,
        expectedRevision: Long? = null) {
        checkRevision(service, expectedRevision)
        val services = read()
        val updated = services.set(service, resolve(services, service, value, replacementKey))
        val profiles = JSONObject()
        updated.profiles.forEach { (engine, profile) -> profiles.put(engine.name, encode(profile, VoiceService.READING)) }
        val inputs = JSONObject()
        updated.inputs.forEach { (engine, profile) -> inputs.put(engine.name, encode(profile, VoiceService.INPUT)) }
        val plain = JSONObject().put("version", 4).put("inputProfiles", inputs).put("input", encode(updated.input, VoiceService.INPUT))
            .put("reading", encode(updated.reading, VoiceService.READING)).put("profiles", profiles)
            .toString().toByteArray(Charsets.UTF_8)
        try {
            val encrypted = cipher.encrypt(plain)
            if (encrypted.size > 262144) throw IOException()
            directory.mkdirs()
            val temporary = File.createTempFile("voice-config-", ".tmp", directory)
            try {
                temporary.outputStream().use { it.write(encrypted); it.fd.sync() }
                Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } finally { temporary.delete() }
            val previous = state.value
            publish(updated, previous.input.revision + if (service == VoiceService.INPUT) 1 else 0,
                previous.reading.revision + if (service == VoiceService.READING) 1 else 0)
        } catch (_: Exception) { throw VoiceFailure(R.string.voice_config_failed) }
        finally { plain.fill(0) }
    }

    /** Preview and catalog requests use the same endpoint and revision checks without writing the draft. */
    @Synchronized fun preview(value: OpenAiVoiceConfig, replacementKey: String?, revision: Long,
        service: VoiceService = VoiceService.READING): VoiceCredentials {
        checkRevision(service, revision)
        val profile = resolve(read(), service, value, replacementKey)
        return VoiceCredentials(profile.config, profile.key)
    }

    private fun resolve(services: Services, service: VoiceService, value: OpenAiVoiceConfig, replacementKey: String?): Profile {
        if (service == VoiceService.READING && value.ttsEngine == VoiceEngineMode.SYSTEM) return Profile()
        val config = value.scopedTo(service).normalized()
        val old = services.lookup(service, config.engine(service))
        if (replacementKey == null && old.key.isNotEmpty() && !config.noAuth && old.config.baseUrl != config.baseUrl)
            throw VoiceFailure(R.string.voice_endpoint_key_changed)
        val key = if (config.noAuth) "" else replacementKey ?: old.key
        if (key.length > 8192 || key.any { it.code !in 33..126 }) throw VoiceFailure(R.string.voice_invalid_config)
        return Profile(config, key)
    }

    private fun checkRevision(service: VoiceService, expected: Long?) {
        if (expected != null && (state.value.error != null || state.value[service].revision != expected))
            throw VoiceFailure(R.string.voice_settings_changed)
    }

    private fun publish(services: Services, inputRevision: Long, readingRevision: Long) {
        mutableState.value = VoiceConfigState(services.input.publicState(inputRevision),
            services.reading.publicState(readingRevision), loaded = true,
            readingProfiles = services.profiles.mapValues { it.value.publicState(readingRevision) },
            inputProfiles = services.inputs.mapValues { it.value.publicState(inputRevision) })
    }

    private fun read(): Services {
        if (!file.exists()) return Services()
        try {
            if (file.length() > 262144) throw IOException()
            val plain = cipher.decrypt(file.readBytes())
            try {
                val json = JSONObject(plain.toString(Charsets.UTF_8))
                return when (json.getInt("version")) {
                    1 -> legacyServices(decode(json, VoiceService.INPUT, legacy = true),
                        decode(json, VoiceService.READING, legacy = true))
                    2 -> legacyServices(decode(json.getJSONObject("input"), VoiceService.INPUT),
                        decode(json.getJSONObject("reading"), VoiceService.READING))
                    3, 4 -> {
                        val input = decode(json.getJSONObject("input"), VoiceService.INPUT)
                        val active = decode(json.getJSONObject("reading"), VoiceService.READING)
                        val archived = decodeProfiles(json.getJSONObject("profiles"), VoiceService.READING, active)
                        val inputs = if (json.getInt("version") == 3) emptyMap() else
                            decodeProfiles(json.getJSONObject("inputProfiles"), VoiceService.INPUT, input)
                        Services(input, active, archived, inputs)
                    }
                    else -> throw IOException()
                }
            } finally { plain.fill(0) }
        } catch (_: Exception) { throw VoiceFailure(R.string.voice_config_failed) }
    }

    private fun decodeProfiles(json: JSONObject, service: VoiceService, active: Profile): Map<VoiceEngineMode, Profile> =
        json.keys().asSequence().associate { name ->
            val item = decode(json.getJSONObject(name), service)
            val mode = item.config.engine(service)
            require(mode.name == name && mode != active.config.engine(service) && mode != VoiceEngineMode.SYSTEM)
            mode to item
        }

    private fun legacyServices(input: Profile, reading: Profile): Services {
        // Old versions retained the OpenAI fields even while Android speech was selected.
        if (reading.config.ttsEngine != VoiceEngineMode.SYSTEM ||
            (reading.key.isEmpty() && reading.config == OpenAiVoiceConfig())) return Services(input, reading)
        val mode = VoiceEngineMode.OPENAI_COMPATIBLE
        return Services(input, Profile(), mapOf(mode to Profile(reading.config.copy(ttsEngine = mode), reading.key)))
    }

    private fun encode(profile: Profile, service: VoiceService): JSONObject = with(profile.config) {
        JSONObject().put("engine", engine(service).name).put("baseUrl", baseUrl)
            .put("noAuth", noAuth).put("apiKey", profile.key).apply {
                if (service == VoiceService.INPUT) put("asrModel", asrModel).put("asrLanguage", asrLanguage)
                    .put("recognitionContext", recognitionContext).put("normalizeNumbers", normalizeNumbers)
                    .put("stopOnSilence", stopOnSilence).put("reviewTranscript", reviewTranscript)
                    .put("assistantSilenceMs", pauseSendMs).put("autoProofread", autoProofread)
                else put("ttsModel", ttsModel).put("ttsVoice", ttsVoice).put("style", style)
            }
    }

    private fun decode(json: JSONObject, service: VoiceService, legacy: Boolean = false): Profile {
        val engineKey = if (!legacy) "engine" else if (service == VoiceService.INPUT) "asrEngine" else "ttsEngine"
        val connection = OpenAiVoiceConfig(baseUrl = json.getString("baseUrl"), noAuth = json.getBoolean("noAuth"))
            .withEngine(service, VoiceEngineMode.valueOf(json.getString(engineKey)))
        val config = (if (service == VoiceService.INPUT) connection.copy(asrModel = json.getString("asrModel"),
            asrLanguage = json.getString("asrLanguage"), recognitionContext = json.optString("recognitionContext", ""),
            stopOnSilence = json.optBoolean("stopOnSilence", false),
            reviewTranscript = json.optBoolean("reviewTranscript", false),
            assistantSilenceMs = json.optInt("assistantSilenceMs", 0),
            autoProofread = json.optBoolean("autoProofread", false),
            normalizeNumbers = json.optBoolean("normalizeNumbers", false)) else connection.copy(ttsModel = json.getString("ttsModel"),
            ttsVoice = json.getString("ttsVoice"), style = json.optString("style", ""))).normalized()
        return Profile(config, if (config.noAuth) "" else json.getString("apiKey"))
    }

    private fun OpenAiVoiceConfig.scopedTo(service: VoiceService): OpenAiVoiceConfig {
        val defaults = OpenAiVoiceConfig()
        return if (service == VoiceService.INPUT) copy(ttsEngine = defaults.ttsEngine,
            ttsModel = defaults.ttsModel, ttsVoice = defaults.ttsVoice, style = "") else copy(asrEngine = defaults.asrEngine,
            asrModel = defaults.asrModel, asrLanguage = defaults.asrLanguage, recognitionContext = "", normalizeNumbers = false, stopOnSilence = false,
            reviewTranscript = false, assistantSilenceMs = 0, autoProofread = false)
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
