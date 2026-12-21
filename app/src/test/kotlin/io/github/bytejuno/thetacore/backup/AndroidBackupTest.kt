package io.github.bytejuno.thetacore.backup

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.AgentDatabase
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.automation.*
import io.github.bytejuno.thetacore.agent.ledger.Risk
import io.github.bytejuno.thetacore.chat.ChatApprovalSettingsStore
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import io.github.bytejuno.thetacore.mcp.McpConnection
import io.github.bytejuno.thetacore.mcp.McpConnectionStore
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import io.github.bytejuno.thetacore.ui.theme.ThemeMode
import io.github.bytejuno.thetacore.ui.theme.Accent
import io.github.bytejuno.thetacore.ui.theme.BuiltInPalette
import io.github.bytejuno.thetacore.ui.theme.BackGestures
import io.github.bytejuno.thetacore.ui.theme.DisplaySizes
import io.github.bytejuno.thetacore.ui.theme.NightSurface
import io.github.bytejuno.thetacore.ui.theme.PaletteStyle
import io.github.bytejuno.thetacore.ui.theme.ThemePreferenceStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AndroidBackupTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun context(directory: File): Context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
        override fun getNoBackupFilesDir() = File(directory, "no_backup").apply { mkdirs() }
        override fun getCacheDir() = File(directory, "cache").apply { mkdirs() }
        override fun getApplicationInfo() = ApplicationInfo(super.getApplicationInfo()).apply { dataDir = directory.path }
    }
    private fun cipher(): AesGcmSecretCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmSecretCipher("test") { key }
    }
    private fun write(root: File, path: String, text: String) = File(root, path).apply { parentFile.mkdirs(); writeText(text) }

    @Test fun olderBackupsKeepPerToolRulesWithoutReactivatingTheLegacyMode() {
        val source = context(temporary.newFolder("source"))
        val target = context(temporary.newFolder("target"))
        val settings = ChatApprovalSettingsStore(source.noBackupFilesDir)
        settings.setToolAsk("host/clock", true)
        settings.setToolRule("host/files", denied = true, risk = Risk.WRITE)
        settings.revoke(setOf("old-grant"))
        val path = "config/chat-approval-v1/settings.properties"
        val current = backupConfiguration(source).single { it.prefix == path }
        val legacy = current.copy(snapshot = { destination ->
            requireNotNull(current.snapshot)(destination)
            destination.writeText(destination.readText().replace("mode=FULL_AUTO", "mode=STRICT"))
        })
        val archive = File(temporary.root, "legacy.zip")
        BackupEngine(listOf(legacy), source.cacheDir, "legacy").export(archive, setOf(BackupSection.CONFIG))
        val restore = backupConfiguration(target).single { it.prefix == path }
        BackupEngine(listOf(restore), target.cacheDir, "current").restore(archive, setOf(BackupSection.CONFIG))
        val restored = ChatApprovalSettingsStore(target.noBackupFilesDir).ensureLoaded()
        assertEquals(ApprovalMode.FULL_AUTO, restored.mode)
        assertEquals(settings.current(), restored)
        val exported = temporary.newFile("reexport.properties")
        requireNotNull(restore.snapshot)(exported)
        assertTrue(exported.readText().contains("mode=FULL_AUTO"))
    }

    @Test fun scheduledBackupRestoresNotesAndProgressWithoutReplayingPendingWork() = runBlocking {
        val source = context(temporary.newFolder("task-source"))
        val target = context(temporary.newFolder("task-target"))
        val task = ScheduledTask(name = "Review", prompt = "Read", model = io.github.bytejuno.thetacore.provider.ModelRef("test", "local"),
            schedule = TaskSchedule(ScheduleKind.DAILY, "UTC", "09:00"), notebook = TaskNotebook("manual", true).withResult("chapter 4", 4200L),
            followDefault = true, reasoning = "medium", toolScope = TaskToolScope.WEB_ONLY, channel = true,
            lastToken = "old", pendingTrial = "trial-private", lastAt = 4200L, status = ScheduledStatus.COMPLETE).recordResult(4800L)
        val running = task.copy(id = java.util.UUID.randomUUID().toString(), status = ScheduledStatus.RUNNING,
            activeToken = "current", nextAt = 9400L, activeDispatch = TaskDispatch(4000L, true),
            activeModel = TaskRunModel("test", "local", "medium"), stopRequested = true)
        val legacy = running.copy(id = java.util.UUID.randomUUID().toString(), activeToken = null)
        ScheduledTaskStore(source.noBackupFilesDir).update { TaskBook(listOf(task, running, legacy)) }
        val location = "config/scheduled-tasks.json"
        val export = backupConfiguration(source).single { it.prefix == location }
        val archive = File(temporary.root, "task-backup.zip")
        BackupEngine(listOf(export), source.cacheDir, "v1").export(archive, setOf(BackupSection.CONFIG))
        val restore = backupConfiguration(target).single { it.prefix == location }
        BackupEngine(listOf(restore), target.cacheDir, "v2").restore(archive, setOf(BackupSection.CONFIG))
        val (read, interrupted, migrated) = ScheduledTaskStore(target.noBackupFilesDir).read().tasks
        assertEquals(task.copy(pendingTrial = null, lastToken = null, runs = emptyList()), read)
        assertEquals(read.copy(id = running.id, enabled = false, status = ScheduledStatus.INTERRUPTED), interrupted)
        assertEquals(interrupted.copy(id = legacy.id), migrated)
    }

    @Test fun actualStoresMigrateBetweenRootsWithoutCredentialsAndRebindScriptPaths() = runBlocking {
        val source = context(temporary.newFolder("source"))
        val target = context(temporary.newFolder("target"))
        val sourceCipher = cipher(); val targetCipher = cipher()
        val workspace = File(source.filesDir, "workspace").apply { mkdirs() }
        val targetWorkspace = File(target.filesDir, "workspace").apply { mkdirs() }
        val appearance = ThemePreferenceStore(source.noBackupFilesDir)
        appearance.setMode(ThemeMode.DARK)
        appearance.setGestures(BackGestures(swipe = false))
        appearance.setSizes(DisplaySizes(95, 127))
        appearance.setPalette(BuiltInPalette(Accent.TEAL, NightSurface.CHARCOAL, PaletteStyle.EXPRESSIVE))
        McpConnectionStore(source.noBackupFilesDir, sourceCipher).save(
            McpConnection("server", "Test server", "https://example.com/mcp", true, "NEVER-EXPORT-TOKEN"))
        write(source.noBackupFilesDir, "provider-credentials-v1/connections.bin", "NEVER-EXPORT-KEY")
        write(source.noBackupFilesDir, "remote-control.json", "NEVER-EXPORT-BEARER")
        write(source.filesDir, "linux-env/rootfs/large.bin", "EXCLUDED-ROOTFS")
        write(workspace, "notes/readme.txt", "workspace")
        write(workspace, "scripts/local.sh", "echo hello")
        write(source.filesDir, "scripts/helper.py", "print(1)")
        write(source.filesDir, "plugins/pkg/1/plugin.zip", "script archive fixture")
        write(source.filesDir, "plugins/native/1/plugin.apk", "APK excluded")
        write(source.filesDir, "script-plugins/pkg/1/run.py", "print(2)")
        write(source.filesDir, "script-plugins/state.json", buildJsonObject {
            putJsonObject("packages") { putJsonObject("pkg") {
                put("name", "Package"); put("version", "1"); put("versionCode", 1); put("enabled", false)
                put("zipPath", File(source.filesDir, "plugins/pkg/1/plugin.zip").path)
                put("runtimeDir", File(source.filesDir, "script-plugins/pkg/1").path)
            } }
            putJsonObject("disabledLocal") { put(File(workspace, "scripts/local.sh").path, true) }
        }.toString())
        val archive = File(temporary.root, "full.zip")
        AndroidAgentStore.open(source.noBackupFilesDir, BundledSQLiteDriver()).use { store ->
            store.createHistory("test").use { it.append(0, listOf(message(Role.USER, textPart("history")))) }
            store.memories.save("durable memory")
        }
        // Native Android SQLite snapshot is exercised with an open WAL writer.
        SQLiteDatabase.openDatabase(File(source.noBackupFilesDir, AgentDatabase.FILE_NAME).path, null,
            SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.enableWriteAheadLogging()
            db.execSQL("CREATE TABLE backup_wal_evidence(value TEXT)")
            db.execSQL("INSERT INTO backup_wal_evidence VALUES ('uncheckpointed')")
            AndroidBackup.engine(source, sourceCipher, workspace).export(archive)
        }
        ZipFile(archive).use { zip ->
            val payload = zip.entries().asSequence().filter { !it.name.endsWith(".db") }
                .joinToString { zip.getInputStream(it).use { stream -> stream.readBytes().toString(Charsets.UTF_8) } }
            assertFalse(payload.contains("NEVER-EXPORT")); assertFalse(payload.contains("EXCLUDED-ROOTFS"))
            assertNull(zip.getEntry("scripts/packages/native/1/plugin.apk"))
            val state = zip.getInputStream(zip.getEntry("scripts/state.json")).reader().readText()
            assertFalse(state.contains(source.filesDir.path.replace("\\", "\\\\")))
        }
        val engine = AndroidBackup.engine(target, targetCipher, targetWorkspace)
        engine.inspect(archive)
        engine.restore(archive, BackupSection.entries.toSet())
        val restoredAppearance = ThemePreferenceStore(target.noBackupFilesDir).current()
        assertEquals(BackGestures(swipe = false), restoredAppearance.gestures)
        assertEquals(ThemeMode.DARK, restoredAppearance.mode)
        assertEquals(DisplaySizes(95, 127), restoredAppearance.sizes)
        assertEquals(BuiltInPalette(Accent.TEAL, NightSurface.CHARCOAL, PaletteStyle.EXPRESSIVE), restoredAppearance.palette)
        val connection = McpConnectionStore(target.noBackupFilesDir, targetCipher).read().single()
        assertEquals("https://example.com/mcp", connection.url); assertFalse(connection.enabled); assertEquals("", connection.token)
        assertEquals("workspace", File(targetWorkspace, "notes/readme.txt").readText())
        assertEquals("echo hello", File(targetWorkspace, "scripts/local.sh").readText())
        val state = Json.parseToJsonElement(File(target.filesDir, "script-plugins/state.json").readText()).jsonObject
        val record = state.getValue("packages").jsonObject.getValue("pkg").jsonObject
        assertEquals(File(target.filesDir, "script-plugins/pkg/1").path, record.getValue("runtimeDir").jsonPrimitive.content)
        assertTrue(File(record.getValue("zipPath").jsonPrimitive.content).isFile)
        assertTrue(File(targetWorkspace, "scripts/local.sh").path in state.getValue("disabledLocal").jsonObject)
        AndroidAgentStore.open(target.noBackupFilesDir, BundledSQLiteDriver()).use { store ->
            assertEquals(listOf("test"), store.sessionIds())
            assertEquals("durable memory", store.memories.search().single().content)
        }
        SQLiteDatabase.openDatabase(File(target.noBackupFilesDir, "agent.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT value FROM backup_wal_evidence", null).use { assertTrue(it.moveToFirst()); assertEquals("uncheckpointed", it.getString(0)) }
        }
    }
}
