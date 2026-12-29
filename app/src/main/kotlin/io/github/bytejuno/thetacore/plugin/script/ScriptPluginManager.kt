package io.github.bytejuno.thetacore.plugin.script

import io.github.bytejuno.thetacore.plugin.FrozenToolCatalog
import io.github.bytejuno.thetacore.sdk.Tool
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal data class InstalledScriptPackageRecord(
    val id: String,
    val name: String,
    val version: String,
    val versionCode: Long,
    val zipPath: String,
    val runtimeDir: String,
    val enabled: Boolean,
    val rollbackCode: Long? = null,
)

/**
 * Manages both compilation-free script forms:
 * - Form A: `type: "script"` ZIP plugin packages stored at `files/plugins/<id>/<versionCode>/plugin.zip`
 *   and extracted to `files/script-plugins/<id>/<versionCode>/` (hot install/update/disable/uninstall).
 * - Form B: Local single-file hot-reload scripts in `files/scripts/` and `<workspace>/scripts/`.
 */
internal class ScriptPluginManager(
    private val filesDir: File,
    private val workspaceDirProvider: () -> File,
    internal val runner: ScriptSubprocessRunner,
) {
    private val lock = Any()
    private val pluginsStorageRoot = File(filesDir, "plugins")
    private val extractedRoot = File(filesDir, "script-plugins")
    private val localScriptsDir = File(filesDir, "scripts")
    private val stateFile = File(extractedRoot, "state.json")

    @Volatile private var catalog: FrozenToolCatalog? = null
    @Volatile private var recoverySuspended: Boolean = false
    @Volatile private var lastFingerprint: String = ""

    private val packages = linkedMapOf<String, InstalledScriptPackageRecord>()
    private val disabledLocalScripts = linkedSetOf<String>()

    private val mutableEntries = MutableStateFlow<List<ManagedScriptEntry>>(emptyList())
    val entries: StateFlow<List<ManagedScriptEntry>> = mutableEntries.asStateFlow()

    fun installedPackages(): List<InstalledScriptPackageRecord> = synchronized(lock) { packages.values.toList() }

    init {
        loadState()
    }

    val managedLocalScriptsDir: File
        get() = localScriptsDir.also { if (!it.exists()) runCatching { it.mkdirs() } }

    fun attachCatalog(catalog: FrozenToolCatalog) {
        this.catalog = catalog
        refreshNow()
    }

    fun setRecoverySuspended(suspended: Boolean) {
        synchronized(lock) {
            recoverySuspended = suspended
            if (suspended) {
                runner.cancelAll()
                catalog?.revokeAllScripts()
                publishUiEntriesLocked(emptyList())
            } else {
                refreshLocked()
            }
        }
    }

    /**
     * Installs or hot-updates a `type: "script"` ZIP package without requiring a host restart.
     * Stores the archive at `files/plugins/<id>/<versionCode>/plugin.zip` and unpacks it to
     * `files/script-plugins/<id>/<versionCode>/`.
     */
    fun installZip(zipFile: File): ScriptPackageManifest {
        require(zipFile.isFile) { "Script ZIP file not found: ${zipFile.absolutePath}" }
        val manifest = readManifestFromZip(zipFile)
        synchronized(lock) {
            val previous = packages[manifest.id]
            require(previous?.versionCode != manifest.versionCode && previous?.rollbackCode != manifest.versionCode) {
                "Use a new versionCode or restore the previous version from the script workbench"
            }
            val destZipDir = File(File(pluginsStorageRoot, manifest.id), manifest.versionCode.toString())
            destZipDir.mkdirs()
            val storedZip = File(destZipDir, "plugin.zip")
            zipFile.copyTo(storedZip, overwrite = true)

            val runtimeDir = File(File(extractedRoot, manifest.id), manifest.versionCode.toString())
            if (runtimeDir.exists()) runtimeDir.deleteRecursively()
            runtimeDir.mkdirs()
            extractZipSafely(storedZip, runtimeDir)

            // Verify every declared tool entry exists inside the extracted package.
            manifest.tools.forEach { tool ->
                val f = File(runtimeDir, tool.entryFile).canonicalFile
                if (!f.isFile || !f.path.startsWith(runtimeDir.canonicalFile.path + File.separator)) {
                    throw IOException("Declared script entry not found in package: ${tool.entryFile}")
                }
                runCatching { f.setExecutable(true, false) }
            }

            runner.cancelNamespace(manifest.id)
            packages[manifest.id] = InstalledScriptPackageRecord(
                id = manifest.id,
                name = manifest.name,
                version = manifest.version,
                versionCode = manifest.versionCode,
                zipPath = storedZip.absolutePath,
                runtimeDir = runtimeDir.absolutePath,
                enabled = previous?.enabled ?: true,
                rollbackCode = previous?.versionCode,
            )
            saveStateLocked()
            refreshLocked()
        }
        return manifest
    }

    /** Only the previously installed version may be restored, not arbitrary leftover directories. */
    fun rollback(entry: ManagedScriptEntry): Boolean = synchronized(lock) {
        val current = packages[entry.id] ?: return false
        val code = current.rollbackCode ?: return false
        if (recoverySuspended || !entry.isZipPackage || current.versionCode != entry.versionCode ||
            entry.rollbackCode != code || code == current.versionCode) return false
        val zip = File(pluginsStorageRoot, "${current.id}/$code/plugin.zip")
        val dir = File(extractedRoot, "${current.id}/$code")
        val manifest = readManifestFromZip(zip)
        if (manifest.id != current.id || manifest.versionCode != code ||
            ScriptMetadataParser.parsePackageManifest(File(dir, "theta-plugin.json").readText()) != manifest) return false
        ZipFile(zip).use { archive ->
            for (tool in manifest.tools) {
                val file = File(dir, tool.entryFile).canonicalFile
                if (!file.isFile || !file.path.startsWith(dir.canonicalPath + File.separator)) return false
                val source = archive.getEntry(tool.entryFile) ?: return false
                if (source.size != file.length()) return false
                val crc = java.util.zip.CRC32()
                file.inputStream().use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        crc.update(buffer, 0, n)
                    }
                }
                if (crc.value != source.crc) return false
            }
        }
        runner.cancelNamespace(current.id)
        packages[current.id] = InstalledScriptPackageRecord(current.id, manifest.name, manifest.version,
            code, zip.absolutePath, dir.absolutePath, current.enabled, current.versionCode)
        try {
            saveStateLocked()
            refreshLocked()
        } catch (error: Exception) {
            packages[current.id] = current
            saveStateLocked()
            refreshLocked()
            throw error
        }
        true
    }

    fun setPackageEnabled(packageId: String, enabled: Boolean): Boolean {
        synchronized(lock) {
            val existing = packages[packageId] ?: return false
            if (!enabled) runner.cancelNamespace(packageId)
            packages[packageId] = existing.copy(enabled = enabled)
            saveStateLocked()
            refreshLocked()
            return true
        }
    }

    fun uninstallPackage(packageId: String): Boolean {
        synchronized(lock) {
            val removed = packages.remove(packageId) ?: return false
            runner.cancelNamespace(packageId)
            catalog?.revokeScripts(packageId)
            runCatching { File(extractedRoot, packageId).deleteRecursively() }
            runCatching { File(pluginsStorageRoot, packageId).deleteRecursively() }
            saveStateLocked()
            refreshLocked()
            return true
        }
    }

    /** Writes a local single-file script into `files/scripts/` and immediately hot-refreshes the catalog. */
    fun writeLocalScript(
        name: String,
        extension: String,
        content: String,
        description: String? = null,
        inputSchema: JsonObject? = null,
    ): ManagedScriptEntry {
        val cleanName = name.trim()
        require(ScriptMetadataParser.isValidToolName(cleanName)) {
            "Invalid script tool name '$cleanName': must match [a-zA-Z][a-zA-Z0-9_-]{0,63}"
        }
        val cleanExt = extension.trim().lowercase().removePrefix(".")
        require(cleanExt in SUPPORTED_SCRIPT_EXTENSIONS) {
            "Unsupported script extension '$cleanExt': expected sh, py, or js"
        }
        val finalContent = if (!description.isNullOrBlank() || inputSchema != null) {
            ScriptMetadataParser.injectHeaderMetadataIfMissing(
                content = content,
                extension = cleanExt,
                name = cleanName,
                description = description?.trim()?.ifEmpty { "Local script tool $cleanName" } ?: "Local script tool $cleanName",
                inputSchema = inputSchema,
            )
        } else {
            content
        }
        val target = File(managedLocalScriptsDir, "$cleanName.$cleanExt")
        target.writeText(finalContent, Charsets.UTF_8)
        runCatching { target.setExecutable(true, false) }
        synchronized(lock) {
            disabledLocalScripts.remove(target.canonicalPath)
            saveStateLocked()
            refreshLocked()
            return mutableEntries.value.firstOrNull { it.path == target.absolutePath }
                ?: ManagedScriptEntry(
                    id = "local/$cleanName",
                    namespace = "local",
                    name = cleanName,
                    toolKey = "script/local/$cleanName",
                    description = description.orEmpty(),
                    path = target.absolutePath,
                    interpreter = ScriptMetadataParser.resolveInterpreter(target),
                    enabled = !recoverySuspended,
                    isZipPackage = false,
                )
        }
    }

    fun setLocalScriptEnabled(pathOrToolKey: String, enabled: Boolean): Boolean {
        synchronized(lock) {
            val target = findLocalScriptFileLocked(pathOrToolKey) ?: return false
            val key = target.canonicalPath
            if (enabled) {
                disabledLocalScripts.remove(key)
            } else {
                disabledLocalScripts.add(key)
                runner.cancelNamespace("local")
            }
            saveStateLocked()
            refreshLocked()
            return true
        }
    }

    fun deleteLocalScript(pathOrToolKey: String): Boolean {
        synchronized(lock) {
            // Also allow uninstalling a script ZIP package by package id.
            if (packages.containsKey(pathOrToolKey)) {
                return uninstallPackage(pathOrToolKey)
            }
            val target = findLocalScriptFileLocked(pathOrToolKey) ?: return false
            val sidecar = File(target.parentFile, "${target.nameWithoutExtension}.json")
            disabledLocalScripts.remove(target.canonicalPath)
            runner.cancelNamespace("local")
            val deleted = target.delete()
            if (sidecar.isFile) runCatching { sidecar.delete() }
            saveStateLocked()
            refreshLocked()
            return deleted
        }
    }

    /** Fast poll check called at step boundaries or UI refresh to detect external file edits/deletes. */
    fun refreshIfChanged(): Boolean {
        synchronized(lock) {
            if (recoverySuspended) return false
            val fp = computeDirectoryFingerprintLocked()
            if (fp == lastFingerprint) return false
            refreshLocked()
            return true
        }
    }

    fun refreshNow() {
        synchronized(lock) {
            refreshLocked()
        }
    }

    private fun refreshLocked() {
        if (recoverySuspended) {
            runner.cancelAll()
            catalog?.revokeAllScripts()
            publishUiEntriesLocked(emptyList())
            return
        }
        val uiEntries = mutableListOf<ManagedScriptEntry>()
        val activeNamespaces = linkedSetOf<String>()

        // 1. Script ZIP packages (Form A)
        packages.values.forEach { rec ->
            val runtimeDir = File(rec.runtimeDir)
            val manifestFile = File(runtimeDir, "theta-plugin.json")
            val manifest = runCatching {
                if (manifestFile.isFile) ScriptMetadataParser.parsePackageManifest(manifestFile.readText(Charsets.UTF_8))
                else null
            }.getOrNull()
            if (manifest != null) {
                val keys = manifest.tools.map { "script/${manifest.id}/${it.name}" }
                if (rec.enabled) {
                    val toolPairs = manifest.tools.mapNotNull { meta ->
                        val scriptFile = File(runtimeDir, meta.entryFile)
                        if (scriptFile.isFile) meta.name to runner.createTool(manifest.id, scriptFile, meta) else null
                    }
                    activeNamespaces += manifest.id
                    catalog?.replaceScripts(manifest.id, "${manifest.versionCode}", toolPairs)
                } else {
                    catalog?.revokeScripts(manifest.id)
                }
                uiEntries += ManagedScriptEntry(
                    id = manifest.id,
                    namespace = manifest.id,
                    name = manifest.name,
                    toolKey = keys.first(),
                    description = manifest.description.ifBlank { "${manifest.tools.size} tool(s)" },
                    path = rec.runtimeDir,
                    interpreter = ScriptMetadataParser.resolveInterpreter(File(runtimeDir, manifest.tools.first().entryFile), manifest.tools.first().interpreter),
                    enabled = rec.enabled,
                    isZipPackage = true,
                    version = manifest.version,
                    versionCode = manifest.versionCode,
                    toolKeys = keys,
                    rollbackCode = rec.rollbackCode,
                    locales = manifest.locales,
                )
            }
        }

        // 2. Local single-file scripts (Form B): files/scripts/ + <workspace>/scripts/
        val localTools = linkedMapOf<String, Pair<String, Tool>>()
        val scanDirs = listOfNotNull(
            localScriptsDir,
            File(workspaceDirProvider(), "scripts").takeIf { it.canonicalPath != localScriptsDir.canonicalPath },
        )
        val selectedPaths = mutableMapOf<String, String>()
        scanDirs.forEach { dir ->
            if (!dir.isDirectory) return@forEach
            val files = dir.listFiles()?.sortedBy { it.name } ?: return@forEach
            for (file in files) {
                if (!file.isFile) continue
                val meta = ScriptMetadataParser.parseSingleFileMetadata(file) ?: continue
                val canonical = file.canonicalPath
                val enabled = canonical !in disabledLocalScripts
                val key = "script/local/${meta.name}"
                val interp = ScriptMetadataParser.resolveInterpreter(file, meta.interpreter)
                val shadowedBy = selectedPaths[meta.name].takeIf { enabled }
                if (enabled && !localTools.containsKey(meta.name)) {
                    selectedPaths[meta.name] = file.absolutePath
                    localTools[meta.name] = meta.name to runner.createTool("local", file, meta)
                }
                uiEntries += ManagedScriptEntry(
                    id = "local/${meta.name}",
                    namespace = "local",
                    name = meta.name,
                    toolKey = key,
                    description = meta.description,
                    path = file.absolutePath,
                    interpreter = interp,
                    shadowedBy = shadowedBy,
                    enabled = enabled,
                    isZipPackage = false,
                )
            }
        }

        if (localTools.isNotEmpty()) {
            activeNamespaces += "local"
            catalog?.replaceScripts("local", "hot-${System.currentTimeMillis()}", localTools.values.toList())
        } else {
            catalog?.revokeScripts("local")
        }

        // Revoke any stale script namespaces that are no longer present.
        catalog?.registeredDefinitions()
            ?.asSequence()
            ?.map { it.toolKey }
            ?.filter { it.startsWith("script/") }
            ?.mapNotNull { it.removePrefix("script/").substringBefore('/', "").takeIf { ns -> ns.isNotEmpty() } }
            ?.distinct()
            ?.filter { it !in activeNamespaces }
            ?.forEach { staleNs -> catalog?.revokeScripts(staleNs) }

        lastFingerprint = computeDirectoryFingerprintLocked()
        publishUiEntriesLocked(uiEntries)
    }

    private fun publishUiEntriesLocked(list: List<ManagedScriptEntry>) {
        mutableEntries.value = list.toList()
    }

    private fun findLocalScriptFileLocked(pathOrToolKey: String): File? {
        val clean = pathOrToolKey.trim()
        val toolName = clean.removePrefix("script/local/").removePrefix("local/")
        val scanDirs = listOf(localScriptsDir, File(workspaceDirProvider(), "scripts"))
        for (dir in scanDirs) {
            if (!dir.isDirectory) continue
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                if (file.absolutePath == clean || file.canonicalPath == clean) return file
                val meta = ScriptMetadataParser.parseSingleFileMetadata(file)
                if (meta != null && (meta.name == toolName || file.name == clean)) return file
            }
        }
        return null
    }

    private fun computeDirectoryFingerprintLocked(): String {
        val sb = StringBuilder()
        listOf(localScriptsDir, File(workspaceDirProvider(), "scripts")).forEach { dir ->
            sb.append("D:").append(dir.absolutePath).append('|')
            if (dir.isDirectory) {
                dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
                    sb.append(f.name).append(':').append(f.length()).append(':').append(f.lastModified()).append(';')
                }
            }
        }
        packages.values.forEach { p ->
            sb.append("P:").append(p.id).append(':').append(p.versionCode).append(':').append(p.enabled).append(';')
        }
        disabledLocalScripts.sorted().forEach { sb.append("X:").append(it).append(';') }
        return sb.toString()
    }

    private fun loadState() {
        if (!stateFile.isFile) return
        runCatching {
            val root = Json.parseToJsonElement(stateFile.readText(Charsets.UTF_8)).jsonObject
            root["packages"]?.jsonObject?.forEach { (id, elem) ->
                val o = elem.jsonObject
                val rec = InstalledScriptPackageRecord(
                    id = id,
                    name = o["name"]?.jsonPrimitive?.contentOrNull ?: id,
                    version = o["version"]?.jsonPrimitive?.contentOrNull ?: "1.0.0",
                    versionCode = o["versionCode"]?.jsonPrimitive?.longOrNull ?: 1L,
                    zipPath = o["zipPath"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    runtimeDir = o["runtimeDir"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    enabled = o["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                    rollbackCode = o["rollbackCode"]?.jsonPrimitive?.longOrNull,
                )
                if (File(rec.runtimeDir).isDirectory) packages[id] = rec
            }
            root["disabledLocal"]?.jsonObject?.keys?.let { disabledLocalScripts.addAll(it) }
        }
    }

    private fun saveStateLocked() {
        extractedRoot.mkdirs()
        val payload = buildJsonObject {
            putJsonObject("packages") {
                packages.forEach { (id, rec) ->
                    putJsonObject(id) {
                        put("name", rec.name)
                        put("version", rec.version)
                        put("versionCode", rec.versionCode)
                        put("zipPath", rec.zipPath)
                        put("runtimeDir", rec.runtimeDir)
                        put("enabled", rec.enabled)
                        rec.rollbackCode?.let { put("rollbackCode", it) }
                    }
                }
            }
            putJsonObject("disabledLocal") {
                disabledLocalScripts.forEach { path -> put(path, true) }
            }
        }.toString()
        val staged = File.createTempFile("state-", ".tmp", extractedRoot)
        try {
            staged.writeText(payload, Charsets.UTF_8)
            java.nio.file.Files.move(staged.toPath(), stateFile.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { staged.delete() }
    }

    companion object {
        fun isScriptPluginZip(zipFile: File): Boolean = runCatching {
            readManifestFromZip(zipFile)
            true
        }.getOrDefault(false)

        internal fun readManifestFromZip(zipFile: File): ScriptPackageManifest {
            ZipFile(zipFile).use { zip ->
                val entry = zip.getEntry("theta-plugin.json")
                    ?: throw IOException("Missing theta-plugin.json in script ZIP")
                val text = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                return ScriptMetadataParser.parsePackageManifest(text)
            }
        }

        private fun extractZipSafely(zipFile: File, destDir: File) {
            val canonicalDest = destDir.canonicalFile
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val normalized = entry.name.trimStart('/')
                    if (normalized.isEmpty()) continue
                    val target = File(destDir, normalized).canonicalFile
                    if (!target.path.startsWith(canonicalDest.path + File.separator) && target != canonicalDest) {
                        throw IOException("ZIP entry escapes target directory: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { input ->
                            FileOutputStream(target).use { output -> input.copyTo(output) }
                        }
                    }
                }
            }
        }
    }
}
