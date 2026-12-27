package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.plugin.validPromptUnicode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID

internal fun mcpRoutingOwnerKey(connectionId: String): String = "mcp/$connectionId"

internal data class AssistantPromptConfig(
    val smartRoutingEnabled: Boolean = true,
    val defaultSystemPrompt: String = "",
    val routingHints: Map<String, String> = emptyMap(),
) {
    fun routingHint(ownerKey: String): String = routingHints[ownerKey].orEmpty()
}

internal object AssistantPromptLimits {
    const val MAX_DEFAULT_PROMPT_CHARS = 16_000
    const val MAX_ROUTING_HINT_CHARS = 300
    const val MAX_ROUTING_HINTS = 128
    const val MAX_OWNER_KEY_CHARS = 256
    const val MAX_FILE_BYTES = 256 * 1024
}

internal object AssistantPromptCodec {
    fun sanitizeDefaultPrompt(raw: String): String {
        val cleaned = raw.replace("\r\n", "\n").replace('\u0000', ' ').trim()
        require(validPromptUnicode(cleaned)) { "Invalid Unicode in default assistant prompt" }
        return if (cleaned.length <= AssistantPromptLimits.MAX_DEFAULT_PROMPT_CHARS) cleaned
        else truncateSafe(cleaned, AssistantPromptLimits.MAX_DEFAULT_PROMPT_CHARS)
    }

    fun sanitizeRoutingHint(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val singleLine = raw.replace(Regex("\\s+"), " ").filterNot { it.isISOControl() }.trim()
        require(validPromptUnicode(singleLine)) { "Invalid Unicode in routing hint" }
        return if (singleLine.length <= AssistantPromptLimits.MAX_ROUTING_HINT_CHARS) singleLine
        else truncateSafe(singleLine, AssistantPromptLimits.MAX_ROUTING_HINT_CHARS)
    }

    fun validOwnerKey(ownerKey: String): Boolean =
        ownerKey.isNotBlank() &&
            ownerKey.length <= AssistantPromptLimits.MAX_OWNER_KEY_CHARS &&
            validPromptUnicode(ownerKey) &&
            ownerKey.none { it.isISOControl() }

    fun encode(config: AssistantPromptConfig): ByteArray {
        val obj = buildJsonObject {
            put("smartRoutingEnabled", config.smartRoutingEnabled)
            put("defaultSystemPrompt", sanitizeDefaultPrompt(config.defaultSystemPrompt))
            putJsonObject("routingHints") {
                config.routingHints.entries
                    .filter { (k, v) -> validOwnerKey(k) && v.isNotBlank() }
                    .sortedBy { it.key }
                    .take(AssistantPromptLimits.MAX_ROUTING_HINTS)
                    .forEach { (k, v) -> put(k, sanitizeRoutingHint(v)) }
            }
        }
        val bytes = obj.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= AssistantPromptLimits.MAX_FILE_BYTES) { "Assistant settings exceed size limit" }
        return bytes
    }

    fun decode(bytes: ByteArray): AssistantPromptConfig {
        require(bytes.size <= AssistantPromptLimits.MAX_FILE_BYTES) { "Assistant settings exceed size limit" }
        val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
        val enabled = root["smartRoutingEnabled"]?.let { elem ->
            require(elem is JsonPrimitive && !elem.isString)
            requireNotNull(elem.booleanOrNull)
        } ?: true
        val prompt = root["defaultSystemPrompt"]?.let { elem ->
            require(elem is JsonPrimitive && elem.isString)
            sanitizeDefaultPrompt(elem.content)
        }.orEmpty()
        val hints = buildMap {
            val rawHints = root["routingHints"] as? JsonObject
            if (rawHints != null) {
                for ((key, value) in rawHints) {
                    if (size >= AssistantPromptLimits.MAX_ROUTING_HINTS) break
                    if (!validOwnerKey(key)) continue
                    val str = (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: continue
                    val clean = sanitizeRoutingHint(str)
                    if (clean.isNotEmpty()) put(key, clean)
                }
            }
        }
        return AssistantPromptConfig(
            smartRoutingEnabled = enabled,
            defaultSystemPrompt = prompt,
            routingHints = hints,
        )
    }

    private fun truncateSafe(text: String, max: Int): String =
        text.take(if (text.length > max && text[max - 1].isHighSurrogate()) max - 1 else max)
}

/**
 * Durable host-owned settings for Theta's Smart Assistant behavior:
 * - Global Smart Assistant & Plugin Routing toggle (default ON)
 * - Global default assistant system prompt (applied across all models)
 * - Optional per-plugin / per-MCP / per-script routing hints
 */
internal class AssistantPromptSettings(directory: File) {
    private val root = directory.toPath().toAbsolutePath().normalize()
    private val file = root.resolve(FILE_NAME)
    private val lock = synchronized(locks) { locks.getOrPut(file.toString()) { Any() } }
    private val mutableState: MutableStateFlow<AssistantPromptConfig>

    init {
        mutableState = synchronized(flows) {
            flows.getOrPut(file.toString()) {
                MutableStateFlow(readInitialLocked())
            }
        }
    }

    val state: StateFlow<AssistantPromptConfig> = mutableState.asStateFlow()

    fun current(): AssistantPromptConfig = mutableState.value

    suspend fun setSmartRoutingEnabled(enabled: Boolean): AssistantPromptConfig = mutate { current ->
        current.copy(smartRoutingEnabled = enabled)
    }

    suspend fun setDefaultSystemPrompt(prompt: String): AssistantPromptConfig = mutate { current ->
        current.copy(defaultSystemPrompt = AssistantPromptCodec.sanitizeDefaultPrompt(prompt))
    }

    suspend fun setRoutingHint(ownerKey: String, hint: String?): AssistantPromptConfig {
        require(AssistantPromptCodec.validOwnerKey(ownerKey)) { "Invalid extension owner key" }
        val clean = AssistantPromptCodec.sanitizeRoutingHint(hint)
        return mutate { current ->
            val next = LinkedHashMap(current.routingHints)
            if (clean.isEmpty()) {
                next.remove(ownerKey)
            } else {
                if (ownerKey !in next && next.size >= AssistantPromptLimits.MAX_ROUTING_HINTS) {
                    next.remove(next.keys.first())
                }
                next[ownerKey] = clean
            }
            current.copy(routingHints = next)
        }
    }

    suspend fun removeRoutingHint(ownerKey: String): AssistantPromptConfig {
        if (ownerKey !in mutableState.value.routingHints) return mutableState.value
        return setRoutingHint(ownerKey, null)
    }

    private suspend fun mutate(transform: (AssistantPromptConfig) -> AssistantPromptConfig): AssistantPromptConfig =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val base = readDiskOrFallbackLocked()
                val next = transform(base)
                writeAtomicLocked(next)
                mutableState.value = next
                next
            }
        }

    private fun readInitialLocked(): AssistantPromptConfig = synchronized(lock) {
        readDiskOrFallbackLocked()
    }

    private fun readDiskOrFallbackLocked(): AssistantPromptConfig {
        checkPathLocked()
        if (Files.notExists(file, NOFOLLOW_LINKS)) return AssistantPromptConfig()
        return runCatching {
            val size = Files.size(file)
            require(size <= AssistantPromptLimits.MAX_FILE_BYTES)
            AssistantPromptCodec.decode(Files.readAllBytes(file))
        }.getOrDefault(AssistantPromptConfig())
    }

    private fun writeAtomicLocked(config: AssistantPromptConfig) {
        Files.createDirectories(root)
        checkPathLocked()
        val bytes = AssistantPromptCodec.encode(config)
        val temp = root.resolve("assistant-settings-${UUID.randomUUID()}.tmp")
        try {
            FileChannel.open(temp, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun checkPathLocked() {
        check(Files.notExists(root, NOFOLLOW_LINKS) || Files.isDirectory(root, NOFOLLOW_LINKS))
        check(Files.notExists(file, NOFOLLOW_LINKS) || Files.isRegularFile(file, NOFOLLOW_LINKS))
    }

    companion object {
        const val FILE_NAME = "assistant-settings.json"
        private val locks = mutableMapOf<String, Any>()
        private val flows = mutableMapOf<String, MutableStateFlow<AssistantPromptConfig>>()
    }
}
