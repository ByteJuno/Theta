package io.github.bytejuno.thetacore.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import io.github.bytejuno.thetacore.agent.ledger.AgentDatabase
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import java.io.File
import kotlinx.serialization.json.*

internal object AndroidBackup {
    const val MIME = "application/zip"
    val MIME_TYPES = arrayOf(MIME, "application/octet-stream")
    fun fileName() = "theta-backup-${System.currentTimeMillis()}.zip"
    fun temporaryRoot(context: Context) = File(context.filesDir.canonicalFile, "backup-transfer")

    fun engine(context: Context, cipher: io.github.bytejuno.thetacore.storage.SecretCipher? = null,
        workspaceOverride: File? = null): BackupEngine {
        val files = context.filesDir.canonicalFile
        val privateRoot = context.noBackupFilesDir.canonicalFile
        val configuredWorkspace = (workspaceOverride ?: WorkspaceManager.get(context).rootDir).absoluteFile
        val workspace = if (configuredWorkspace == File(context.filesDir, "workspace").absoluteFile)
            File(files, "workspace") else configuredWorkspace
        // A custom workspace must not encompass private app storage, caches or the Linux image.
        val work = workspace.toPath()
        listOf(privateRoot, context.cacheDir.canonicalFile, File(files, "linux-env"), temporaryRoot(context),
            File(files, "scripts"), File(files, "plugins"), File(files, "script-plugins"),
            File(File(context.applicationInfo.dataDir).canonicalFile, "shared_prefs")).forEach {
            require(!work.startsWith(it.toPath()) && !it.toPath().startsWith(work))
        }
        require(work != files.toPath() && !files.toPath().startsWith(work))
        val database = File(privateRoot, AgentDatabase.FILE_NAME)
        val targets = backupConfiguration(context) + portableSettingsTargets(context, cipher) + listOf(
            BackupTarget("sessions/agent.db", BackupSection.SESSIONS_AND_MEMORY, database,
                snapshot = { output -> snapshotDatabase(database, output) }, validate = ::validateDatabase,
                companions = listOf("-wal", "-shm", "-journal").map { File(database.path + it) }, required = true),
            BackupTarget("workspace", BackupSection.WORKSPACE, workspace, directory = true,
                include = { it != "scripts" && !it.startsWith("scripts/") }),
            BackupTarget("scripts/workspace", BackupSection.SCRIPTS, File(workspace, "scripts"), directory = true),
            BackupTarget("scripts/local", BackupSection.SCRIPTS, File(files, "scripts"), directory = true),
            BackupTarget("scripts/packages", BackupSection.SCRIPTS, File(files, "plugins"), directory = true,
                include = { it.matches(Regex("[a-zA-Z0-9_.-]+/[0-9]+/plugin\\.zip")) }),
            BackupTarget("scripts/runtime", BackupSection.SCRIPTS, File(files, "script-plugins"), directory = true,
                include = { it != "state.json" }),
            BackupTarget("scripts/state.json", BackupSection.SCRIPTS, File(files, "script-plugins/state.json"),
                snapshot = { output -> output.writeText(portableScriptState(File(files, "script-plugins/state.json"), files, workspace, false)) },
                validate = { portableScriptState(it, files, workspace, true); Unit },
                prepareRestore = { it.writeText(portableScriptState(it, files, workspace, true)) }),
        )
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
        return BackupEngine(targets, temporaryRoot(context), version, rootAccess = SuBackupAccess())
    }

    internal fun snapshotDatabase(source: File, output: File) {
        BackupEngine.checkParents(source.toPath())
        SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READWRITE,
            { throw java.io.IOException("Source database is corrupt; original retained") }).use { db ->
            db.execSQL("VACUUM INTO ?", arrayOf(output.path))
        }
        validateDatabase(output)
    }

    internal fun validateDatabase(file: File) {
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("PRAGMA quick_check", null).use { require(it.moveToFirst() && it.getString(0) == "ok") }
            db.rawQuery("PRAGMA application_id", null).use { require(it.moveToFirst() && it.getInt(0) == 0x54485441) }
            db.rawQuery("PRAGMA user_version", null).use { require(it.moveToFirst() && it.getInt(0) in 1..AgentDatabase.SCHEMA_VERSION) }
        }
    }

    private fun portableScriptState(input: File, files: File, workspace: File, restore: Boolean): String {
        require(input.length() <= 1024 * 1024)
        val obj = Json.parseToJsonElement(input.readText()).jsonObject
        return buildJsonObject {
            putJsonObject("packages") {
                obj.getValue("packages").jsonObject.forEach { (id, item) ->
                    require(id.matches(Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}")) && id != "." && id != "..")
                    val record = item.jsonObject
                    val version = record.getValue("versionCode").jsonPrimitive.long
                    require(version >= 0)
                    putJsonObject(id) {
                        for (key in listOf("name", "version", "versionCode", "enabled")) put(key, record.getValue(key))
                        put("zipPath", if (restore) File(files, "plugins/$id/$version/plugin.zip").path else "plugins/$id/$version/plugin.zip")
                        put("runtimeDir", if (restore) File(files, "script-plugins/$id/$version").path else "script-plugins/$id/$version")
                    }
                }
            }
            putJsonObject("disabledLocal") {
                obj.getValue("disabledLocal").jsonObject.keys.forEach { path ->
                    val portable = if (restore) path else when {
                        path.startsWith(File(files, "scripts").path + File.separator) -> "local/" + File(path).name
                        path.startsWith(File(workspace, "scripts").path + File.separator) -> "workspace/" + File(path).name
                        else -> return@forEach
                    }
                    require(portable.matches(Regex("(local|workspace)/[a-zA-Z0-9_.-]+")))
                    BackupEngine.safePath(portable)
                    val target = if (!restore) portable else File(
                        if (portable.startsWith("local/")) File(files, "scripts") else File(workspace, "scripts"), portable.substringAfter('/')).path
                    put(target, true)
                }
            }
        }.toString()
    }
}
