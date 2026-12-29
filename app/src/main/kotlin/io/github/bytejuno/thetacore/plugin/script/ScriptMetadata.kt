package io.github.bytejuno.thetacore.plugin.script

import io.github.bytejuno.thetacore.sdk.ToolRisk
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal val SUPPORTED_SCRIPT_EXTENSIONS = setOf("sh", "py", "js")

internal data class ScriptToolMetadata(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val entryFile: String,
    val risk: ToolRisk = ToolRisk.WRITE,
    val timeoutMs: Long = 30_000L,
    val interpreter: String? = null,
)

internal data class ScriptPackageManifest(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Long,
    val description: String,
    val tools: List<ScriptToolMetadata>,
    val locales: Map<String, io.github.bytejuno.thetacore.plugin.market.LocalizedPluginText> = emptyMap(),
)

internal data class ManagedScriptEntry(
    val id: String,
    val namespace: String,
    val name: String,
    val toolKey: String,
    val description: String,
    val path: String,
    val interpreter: String,
    val enabled: Boolean,
    val isZipPackage: Boolean,
    val version: String? = null,
    val versionCode: Long? = null,
    val toolKeys: List<String> = listOf(toolKey),
    val shadowedBy: String? = null,
    val rollbackCode: Long? = null,
    val locales: Map<String, io.github.bytejuno.thetacore.plugin.market.LocalizedPluginText> = emptyMap(),
)

internal object ScriptMetadataParser {
    private val ID_PATTERN = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}")
    private val TOOL_NAME_PATTERN = Regex("[a-zA-Z][a-zA-Z0-9_-]{0,63}")
    private val HEADER_MARKER = Regex("^\\s*(?:#|//)\\s*@theta-tool\\s*(.*)$")

    val defaultInputSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {}
        put("additionalProperties", true)
    }

    fun isValidToolName(name: String): Boolean = TOOL_NAME_PATTERN.matches(name)
    fun isValidPackageId(id: String): Boolean = ID_PATTERN.matches(id)

    fun parsePackageManifest(jsonText: String): ScriptPackageManifest {
        val obj = Json.parseToJsonElement(jsonText).jsonObject
        val type = obj["type"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
        require(type == "script") { "Expected theta-plugin.json type='script', got '$type'" }
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        require(isValidPackageId(id)) { "Invalid script plugin id: '$id'" }
        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { id } ?: id
        val version = obj["version"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { "1.0.0" } ?: "1.0.0"
        val versionCode = obj["versionCode"]?.jsonPrimitive?.longOrNull?.takeIf { it > 0L } ?: 1L
        val description = obj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val toolsArr = obj["tools"]?.jsonArray ?: emptyList()
        val tools = toolsArr.map { elem ->
            val t = elem.jsonObject
            val toolName = t["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            require(isValidToolName(toolName)) { "Invalid script tool name: '$toolName'" }
            val entry = t["entry"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: t["script"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: throw IllegalArgumentException("Script tool '$toolName' missing 'entry' path")
            require(!entry.startsWith("/") && !entry.contains("..")) { "Invalid script entry path: $entry" }
            val desc = t["description"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { "Script tool $toolName" }
                ?: "Script tool $toolName"
            val schema = (t["inputSchema"] as? JsonObject) ?: defaultInputSchema
            val risk = parseRisk(t["risk"]?.jsonPrimitive?.contentOrNull)
            val timeoutMs = (t["timeoutMs"]?.jsonPrimitive?.longOrNull ?: 30_000L).coerceIn(1_000L, 300_000L)
            val interpreter = t["interpreter"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ScriptToolMetadata(
                name = toolName,
                description = desc,
                inputSchema = schema,
                entryFile = entry,
                risk = risk,
                timeoutMs = timeoutMs,
                interpreter = interpreter,
            )
        }
        require(tools.isNotEmpty()) { "Script plugin '$id' must declare at least one tool" }
        val locales = io.github.bytejuno.thetacore.plugin.market.parsePluginLocales(obj["locales"], strict = false)
        return ScriptPackageManifest(id, name, version, versionCode, description, tools, locales = locales)
    }

    /**
     * Parses metadata for a single local script file (`.sh`, `.py`, `.js`):
     * 1. Sidecar `<stem>.json` file in the same directory (if present)
     * 2. Header comment block `# @theta-tool { ... }` or `// @theta-tool { ... }` (single or multi-line)
     * 3. Fallback default metadata derived from filename (when valid identifier).
     */
    fun parseSingleFileMetadata(scriptFile: File): ScriptToolMetadata? {
        val ext = scriptFile.extension.lowercase()
        if (ext !in SUPPORTED_SCRIPT_EXTENSIONS) return null
        val stem = scriptFile.nameWithoutExtension
        val sidecar = File(scriptFile.parentFile, "$stem.json")
        val sidecarObj = if (sidecar.isFile) {
            runCatching { Json.parseToJsonElement(sidecar.readText(Charsets.UTF_8)).jsonObject }.getOrNull()
        } else {
            null
        }
        val headerObj = if (sidecarObj == null) {
            runCatching { parseHeaderMetadata(scriptFile.readText(Charsets.UTF_8)) }.getOrNull()
        } else {
            null
        }
        val meta = sidecarObj ?: headerObj
        val rawName = meta?.get("name")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: stem
        val cleanName = rawName.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        if (!isValidToolName(cleanName)) return null
        val description = meta?.get("description")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Local script tool ($ext): ${scriptFile.name}"
        val schema = (meta?.get("inputSchema") as? JsonObject) ?: defaultInputSchema
        val risk = parseRisk(meta?.get("risk")?.jsonPrimitive?.contentOrNull)
        val timeoutMs = (meta?.get("timeoutMs")?.jsonPrimitive?.longOrNull ?: 30_000L).coerceIn(1_000L, 300_000L)
        val interpreter = meta?.get("interpreter")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        return ScriptToolMetadata(
            name = cleanName,
            description = description,
            inputSchema = schema,
            entryFile = scriptFile.name,
            risk = risk,
            timeoutMs = timeoutMs,
            interpreter = interpreter,
        )
    }

    internal fun parseHeaderMetadata(content: String): JsonObject? {
        val lines = content.lineSequence().take(60).toList()
        for (i in lines.indices) {
            val match = HEADER_MARKER.matchEntire(lines[i]) ?: continue
            val firstPayload = match.groupValues[1].trim()
            if (firstPayload.startsWith("{")) {
                // Try single-line JSON first
                runCatching { return Json.parseToJsonElement(firstPayload).jsonObject }
                // Try collecting subsequent commented lines until valid JSON object closes
                val buf = StringBuilder(firstPayload)
                for (j in (i + 1) until lines.size) {
                    val trimmed = lines[j].trim()
                    val stripped = when {
                        trimmed.startsWith("#") -> trimmed.removePrefix("#").trim()
                        trimmed.startsWith("//") -> trimmed.removePrefix("//").trim()
                        else -> break
                    }
                    buf.append('\n').append(stripped)
                    runCatching { return Json.parseToJsonElement(buf.toString()).jsonObject }
                }
            } else if (firstPayload.isEmpty()) {
                val buf = StringBuilder()
                for (j in (i + 1) until lines.size) {
                    val trimmed = lines[j].trim()
                    val stripped = when {
                        trimmed.startsWith("#") -> trimmed.removePrefix("#").trim()
                        trimmed.startsWith("//") -> trimmed.removePrefix("//").trim()
                        else -> break
                    }
                    buf.append('\n').append(stripped)
                    if (buf.isNotBlank()) {
                        runCatching { return Json.parseToJsonElement(buf.toString()).jsonObject }
                    }
                }
            }
        }
        return null
    }

    fun resolveInterpreter(scriptFile: File, declaredInterpreter: String? = null): String {
        declaredInterpreter?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val firstLine = runCatching {
            scriptFile.bufferedReader(Charsets.UTF_8).use { it.readLine() }
        }.getOrNull()?.trim().orEmpty()
        if (firstLine.startsWith("#!")) {
            val shebang = firstLine.removePrefix("#!").trim()
            if (shebang.isNotEmpty()) {
                val parts = shebang.split(Regex("\\s+"))
                return if (parts.first().endsWith("/env") && parts.size >= 2) parts[1] else parts.first()
            }
        }
        return when (scriptFile.extension.lowercase()) {
            "py" -> "python3"
            "js" -> "node"
            else -> "sh"
        }
    }

    fun injectHeaderMetadataIfMissing(
        content: String,
        extension: String,
        name: String,
        description: String,
        inputSchema: JsonObject?,
    ): String {
        if (parseHeaderMetadata(content) != null) return content
        val metaJson = buildJsonObject {
            put("name", name)
            put("description", description)
            if (inputSchema != null) put("inputSchema", inputSchema)
        }.toString()
        val prefix = if (extension.lowercase() == "js") "//" else "#"
        val headerLine = "$prefix @theta-tool $metaJson"
        val lines = content.lines()
        return if (lines.isNotEmpty() && lines.first().startsWith("#!")) {
            buildString {
                append(lines.first()).append('\n')
                append(headerLine).append('\n')
                if (lines.size > 1) append(lines.drop(1).joinToString("\n"))
            }
        } else {
            "$headerLine\n$content"
        }
    }

    private fun parseRisk(raw: String?): ToolRisk = when (raw?.trim()?.uppercase()) {
        "READ" -> ToolRisk.READ
        "DEVICE_CONTROL" -> ToolRisk.DEVICE_CONTROL
        "ROOT" -> ToolRisk.ROOT
        else -> ToolRisk.WRITE
    }
}
