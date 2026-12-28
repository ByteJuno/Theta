package io.github.bytejuno.thetacore.backup

import kotlinx.serialization.json.*

internal enum class BackupSection { CONFIG, SESSIONS_AND_MEMORY, WORKSPACE, SCRIPTS }

internal data class BackupFile(val path: String, val section: BackupSection, val sizeBytes: Long, val sha256: String)
internal data class BackupManifest(
    val schema: Int = 1,
    val createdAtEpochMs: Long,
    val appVersion: String,
    val sections: Set<BackupSection>,
    val files: List<BackupFile>,
) {
    fun encode(): ByteArray = buildJsonObject {
        put("schema", schema); put("createdAtEpochMs", createdAtEpochMs); put("appVersion", appVersion)
        put("sections", JsonArray(sections.sortedBy { it.ordinal }.map { JsonPrimitive(it.name) }))
        put("files", JsonArray(files.map { file -> buildJsonObject {
            put("path", file.path); put("section", file.section.name)
            put("sizeBytes", file.sizeBytes); put("sha256", file.sha256)
        } }))
    }.toString().toByteArray(Charsets.UTF_8)

    companion object {
        const val NAME = "theta-backup.json"
        fun decode(bytes: ByteArray): BackupManifest {
            val obj = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            require(obj.keys == setOf("schema", "createdAtEpochMs", "appVersion", "sections", "files"))
            val sections = obj.getValue("sections").jsonArray.map { BackupSection.valueOf(it.jsonPrimitive.content) }
            require(sections.isNotEmpty() && sections.distinct().size == sections.size)
            return BackupManifest(obj.getValue("schema").jsonPrimitive.int,
                obj.getValue("createdAtEpochMs").jsonPrimitive.long,
                obj.getValue("appVersion").jsonPrimitive.content, sections.toSet(),
                obj.getValue("files").jsonArray.map { item ->
                    val file = item.jsonObject
                    require(file.keys == setOf("path", "section", "sizeBytes", "sha256"))
                    BackupFile(file.getValue("path").jsonPrimitive.content,
                        BackupSection.valueOf(file.getValue("section").jsonPrimitive.content),
                        file.getValue("sizeBytes").jsonPrimitive.long, file.getValue("sha256").jsonPrimitive.content)
                }).also {
                require(it.schema == 1 && it.createdAtEpochMs > 0 && it.appVersion.isNotBlank() && it.appVersion.length <= 128)
            }
        }
    }
}

internal data class BackupPreview(
    val manifest: BackupManifest,
    /** Entries the app uid could not read and root could not read either; absent from the archive. */
    val skipped: List<String> = emptyList(),
    /** Entries the app uid was denied but root read successfully, so the archive stays complete. */
    val elevated: List<String> = emptyList(),
) {
    val createdAtEpochMs get() = manifest.createdAtEpochMs
    val sections get() = manifest.sections
    val fileCount get() = manifest.files.size
    val totalBytes get() = manifest.files.sumOf { it.sizeBytes }
}

internal data class BackupLimits(
    val totalBytes: Long = 4L * 1024 * 1024 * 1024,
    val fileBytes: Long = 2L * 1024 * 1024 * 1024,
    val entries: Int = 50_000,
    val manifestBytes: Int = 16 * 1024 * 1024,
) {
    fun maxArchiveBytes(): Long =
        totalBytes + manifestBytes + entries.toLong() * 256L + 4L * 1024 * 1024
}

internal enum class BackupLimit(val code: String, val detail: String) {
    FILE_SIZE("limit_file", "Single file exceeds the backup size limit"),
    TOTAL_SIZE("limit_total", "Backup data exceeds the total size limit"),
    ENTRY_COUNT("limit_entries", "Backup contains too many files"),
    MANIFEST_SIZE("limit_manifest", "Backup manifest exceeds the size limit"),
}

internal class BackupLimitException(val limit: BackupLimit) : IllegalArgumentException(limit.detail)
