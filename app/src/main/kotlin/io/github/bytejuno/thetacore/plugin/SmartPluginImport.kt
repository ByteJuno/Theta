package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.hook.HookImport
import io.github.bytejuno.thetacore.hook.bounded
import io.github.bytejuno.thetacore.plugin.script.ScriptMetadataParser
import io.github.bytejuno.thetacore.plugin.script.ScriptPackageManifest
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile
import org.json.JSONObject

private const val MAX_LOCAL_SCRIPT_BYTES = 1024 * 1024

internal enum class DetectedPluginKind {
    CODE,
    HOOK_ONLY,
    DATA,
    SCRIPT_ZIP,
    SCRIPT_FILE,
}

internal class StagedLocalHook(val file: File, val hook: HookImport)
internal class StagedLocalScriptZip(val file: File, val manifest: ScriptPackageManifest)
internal class StagedLocalScriptFile(
    val file: File,
    val toolName: String,
    val extension: String,
    val content: String,
)

internal sealed interface SmartStage {
    class Code(val staged: StagedPlugin) : SmartStage
    class Data(val staged: StagedPluginData) : SmartStage
    class Hook(val staged: StagedLocalHook) : SmartStage
    class ScriptZip(val staged: StagedLocalScriptZip) : SmartStage
    class ScriptFile(val staged: StagedLocalScriptFile) : SmartStage
}

/**
 * Inspects a staged local file (bounded, without extracting) to route APKs, hybrid Dex+Hook APKs,
 * pure Hook APKs, Data ZIPs, Script ZIPs, and standalone `.sh`/`.py`/`.js` scripts from one picker.
 */
internal fun detectPluginKind(file: File, displayName: String? = null): DetectedPluginKind {
    require(file.isFile) { "Plugin file does not exist" }
    val lowerName = (displayName ?: file.name).lowercase()
    val hasZipMagic = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(4)
            input.read(header) == 4 &&
                header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() && header[3] == 0x04.toByte()
        }
    }.getOrDefault(false)

    val ext = lowerName.substringAfterLast('.', "")
    if (!hasZipMagic && ext in setOf("py", "sh", "js")) {
        if (file.length() <= MAX_LOCAL_SCRIPT_BYTES) {
            decodeUtf8Strict(file.readBytes())
            return DetectedPluginKind.SCRIPT_FILE
        }
        throw PluginPackageException("Script file exceeds 1 MiB limit", PluginFailureReason.UNKNOWN)
    }
    if (!hasZipMagic) {
        throw PluginPackageException("Unsupported plugin package format", PluginFailureReason.UNKNOWN)
    }

    return ZipFile(file).use { zip ->
        val dexEntry = zip.getEntry("assets/theta-plugin.json")
        val hookEntry = zip.getEntry("assets/theta-hook.json")
        val rootEntry = zip.getEntry("theta-plugin.json")
        when {
            dexEntry != null -> {
                if (hookEntry != null) {
                    val dexJson = readManifestJson(zip, dexEntry.name)
                    val hookJson = readManifestJson(zip, hookEntry.name)
                    val dexClass = dexJson.optString("entry", "")
                    val hookClass = hookJson.optString("entry", "")
                    if (dexClass.isNotBlank() && dexClass == hookClass) {
                        DetectedPluginKind.HOOK_ONLY
                    } else {
                        DetectedPluginKind.CODE
                    }
                } else {
                    DetectedPluginKind.CODE
                }
            }
            hookEntry != null -> DetectedPluginKind.HOOK_ONLY
            rootEntry != null -> {
                val rootJson = readManifestJson(zip, rootEntry.name)
                when (rootJson.optString("type", "")) {
                    "script" -> DetectedPluginKind.SCRIPT_ZIP
                    "data" -> DetectedPluginKind.DATA
                    else -> throw PluginPackageException("Unknown root plugin manifest type", PluginFailureReason.UNKNOWN)
                }
            }
            else -> throw PluginPackageException("Missing Theta plugin manifest", PluginFailureReason.UNKNOWN)
        }
    }
}

internal fun sanitizeScriptToolName(displayName: String?): String {
    val base = (displayName ?: "script")
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .substringBeforeLast('.')
        .replace(Regex("[^A-Za-z0-9_-]"), "_")
        .trim('_', '-')
    val candidate = when {
        base.isEmpty() -> "custom_script"
        !base[0].isLetter() -> "s_$base"
        else -> base
    }.take(64)
    return if (ScriptMetadataParser.isValidToolName(candidate)) candidate else "custom_script"
}

internal fun decodeUtf8Strict(bytes: ByteArray): String =
    try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (error: Exception) {
        throw PluginPackageException("Script file must be valid UTF-8 text", PluginFailureReason.UNKNOWN, error)
    }

private fun readManifestJson(zip: ZipFile, name: String): JSONObject {
    val entry = zip.getEntry(name) ?: throw PluginPackageException("Missing manifest: $name")
    val bytes = zip.getInputStream(entry).use { it.bounded(64 * 1024) }
    return try {
        JSONObject(bytes.decodeToString())
    } catch (error: Exception) {
        throw PluginPackageException("Invalid JSON manifest: $name", PluginFailureReason.UNKNOWN, error)
    }
}
