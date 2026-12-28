package io.github.bytejuno.thetacore.backup

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupEngineTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root get() = temporary.root
    private fun file(name: String, value: String): File = File(root, name).apply { parentFile.mkdirs(); writeText(value) }
    private fun targets() = listOf(
        BackupTarget("config/theme.json", BackupSection.CONFIG, File(root, "private/theme.json")),
        BackupTarget("sessions/agent.db", BackupSection.SESSIONS_AND_MEMORY, File(root, "private/agent.db"),
            snapshot = { output -> BundledSQLiteDriver().open(File(root, "private/agent.db").path).use { db ->
                db.prepare("VACUUM INTO ?").use { it.bindText(1, output.path); it.step() }
            } }, companions = listOf("-wal", "-shm", "-journal").map { File(root, "private/agent.db$it") }),
        BackupTarget("workspace", BackupSection.WORKSPACE, File(root, "workspace"), directory = true),
        BackupTarget("scripts", BackupSection.SCRIPTS, File(root, "scripts"), directory = true),
    )
    private fun engine(fault: (Int) -> Unit = {}, limits: BackupLimits = BackupLimits(),
                       rootAccess: BackupRootAccess? = null) =
        BackupEngine(targets(), File(root, "temporary"), "1.0-test", limits, fault, rootAccess)
    private fun seed() {
        file("private/theme.json", "{\"mode\":\"DARK\"}")
        file("workspace/a/note.txt", "workspace-你好")
        file("scripts/tool.py", "print('hello')")
    }
    private fun archive() = File(root, "backup.zip")
    private fun expectRejected(action: () -> Unit) {
        try { action(); fail("Expected archive rejection") } catch (expected: IllegalArgumentException) { }
    }
    private fun expectLimit(kind: BackupLimit, action: () -> Unit) {
        try { action(); fail("Expected backup limit rejection: $kind") }
        catch (expected: BackupLimitException) { assertEquals(kind, expected.limit) }
    }
    private fun rewrite(input: File, change: (String, ByteArray) -> Pair<String, ByteArray>): File {
        val output = File(root, "changed.zip")
        ZipFile(input).use { zip -> ZipOutputStream(output.outputStream()).use { result ->
            zip.entries().asSequence().forEach { entry ->
                val (name, bytes) = change(entry.name, zip.getInputStream(entry).use { it.readBytes() })
                result.putNextEntry(ZipEntry(name)); result.write(bytes); result.closeEntry()
            }
        } }
        return output
    }

    @Test fun fullRoundTripIncludesCommittedWalSessionsAndMemoryAndRemovesStaleFiles() {
        seed()
        val database = File(root, "private/agent.db")
        val driver = BundledSQLiteDriver()
        driver.open(database.path).use { db ->
            fun sql(value: String) { db.prepare(value).use { it.step() } }
            sql("PRAGMA journal_mode=WAL"); sql("PRAGMA wal_autocheckpoint=0")
            sql("CREATE TABLE sessions(id TEXT, message TEXT)")
            sql("CREATE TABLE memories(content TEXT)")
            sql("PRAGMA wal_checkpoint(TRUNCATE)")
            sql("INSERT INTO sessions VALUES ('session-1', 'WAL history')")
            sql("INSERT INTO memories VALUES ('WAL memory')")
            assertTrue(File(database.path + "-wal").length() > 0)
            engine().export(archive())
        }
        val preview = engine().inspect(archive())
        assertEquals(BackupSection.entries.toSet(), preview.sections)
        assertEquals(4, preview.fileCount)
        assertEquals(1, preview.manifest.schema)
        assertTrue(preview.totalBytes > 0)
        file("private/theme.json", "changed")
        database.delete()
        file("private/agent.db-wal", "stale WAL")
        file("workspace/a/note.txt", "changed")
        file("workspace/obsolete.txt", "remove me")
        File(root, "scripts/tool.py").delete()
        assertTrue(engine().restore(archive(), BackupSection.entries.toSet()).restartRequired)
        assertEquals("{\"mode\":\"DARK\"}", File(root, "private/theme.json").readText())
        assertEquals("workspace-你好", File(root, "workspace/a/note.txt").readText())
        assertFalse(File(root, "workspace/obsolete.txt").exists())
        assertFalse(File(database.path + "-wal").exists())
        assertEquals("print('hello')", File(root, "scripts/tool.py").readText())
        driver.open(database.path).use { db ->
            db.prepare("SELECT message FROM sessions").use { assertTrue(it.step()); assertEquals("WAL history", it.getText(0)) }
            db.prepare("SELECT content FROM memories").use { assertTrue(it.step()); assertEquals("WAL memory", it.getText(0)) }
        }
        assertEquals(emptyList<String>(), File(root, "temporary").listFiles()!!.map { it.name })
    }

    @Test fun preciseWhitelistExcludesSecretsRootfsCachesAndUnselectedSections() {
        seed()
        for (name in listOf("private/api-key.bin", "private/mcp-connections.bin", "private/remote-control.json",
            "no_backup/cipher.bin", "linux-env/rootfs/large", "workspace/linux-env/rootfs/large",
            "workspace/cache/large", "workspace/.env", "workspace/secret.json", "scripts/access-token.txt")) file(name, "SECRET")
        engine().export(archive())
        ZipFile(archive()).use { zip ->
            assertEquals(setOf("theta-backup.json", "config/theme.json", "workspace/a/note.txt", "scripts/tool.py"),
                zip.entries().asSequence().map { it.name }.toSet())
        }
        engine().export(archive(), setOf(BackupSection.SCRIPTS))
        assertEquals(setOf(BackupSection.SCRIPTS), engine().inspect(archive()).sections)
        file("private/theme.json", "keep config")
        file("scripts/tool.py", "changed")
        engine().restore(archive(), setOf(BackupSection.SCRIPTS))
        assertEquals("keep config", File(root, "private/theme.json").readText())
        assertEquals("SECRET", File(root, "scripts/access-token.txt").readText())
    }

    @Test fun tamperedUnselectedPayloadIsRejectedBeforeAnyLiveMutation() {
        seed(); engine().export(archive())
        val bad = rewrite(archive()) { name, bytes -> name to if (name == "scripts/tool.py") ByteArray(bytes.size) { 'x'.code.toByte() } else bytes }
        file("private/theme.json", "current original")
        expectRejected { engine().inspect(bad) }
        expectRejected { engine().restore(bad, setOf(BackupSection.CONFIG)) }
        assertEquals("current original", File(root, "private/theme.json").readText())
        assertEquals("workspace-你好", File(root, "workspace/a/note.txt").readText())
    }

    @Test fun traversalAbsoluteBackslashAndUnlistedEntriesAreRejected() {
        seed(); engine().export(archive())
        for (path in listOf("../escape", "/escape", "C:/escape", "workspace\\escape", "workspace/./escape", "workspace/extra")) {
            val bad = rewrite(archive()) { name, bytes -> (if (name == "scripts/tool.py") path else name) to bytes }
            expectRejected { engine().inspect(bad) }
        }
        assertFalse(File(root.parentFile, "escape").exists())
    }

    @Test fun illegalManifestSchemaSizeSectionDuplicateAndDigestAreRejected() {
        seed(); engine().export(archive())
        val manifest = engine().inspect(archive()).manifest
        val cases = listOf(
            manifest.copy(schema = 2), manifest.copy(createdAtEpochMs = -1),
            manifest.copy(files = manifest.files + manifest.files.first()),
            manifest.copy(files = manifest.files.map { it.copy(sizeBytes = -1) }),
            manifest.copy(files = manifest.files.map { it.copy(sha256 = "xyz") }),
            manifest.copy(files = manifest.files.map { it.copy(section = BackupSection.SESSIONS_AND_MEMORY) }),
            manifest.copy(files = manifest.files.drop(1)),
        )
        cases.forEach { invalid ->
            val bad = rewrite(archive()) { name, bytes -> name to if (name == BackupManifest.NAME) invalid.encode() else bytes }
            expectRejected { engine().inspect(bad) }
        }
    }

    @Test fun boundedInflationFileCountAndManifestSizeFailClosed() {
        seed(); file("workspace/compressible", "a".repeat(8192)); engine().export(archive())
        for (limits in listOf(BackupLimits(fileBytes = 100), BackupLimits(totalBytes = 100),
            BackupLimits(entries = 1), BackupLimits(manifestBytes = 32))) {
            expectRejected { engine(limits = limits).restore(archive(), BackupSection.entries.toSet()) }
            assertEquals("workspace-你好", File(root, "workspace/a/note.txt").readText())
        }
    }

    @Test fun exportLimitFailuresCarryTypedReasons() {
        seed(); file("workspace/compressible", "a".repeat(8192))
        expectLimit(BackupLimit.FILE_SIZE) { engine(limits = BackupLimits(fileBytes = 100)).export(archive()) }
        expectLimit(BackupLimit.TOTAL_SIZE) { engine(limits = BackupLimits(totalBytes = 100)).export(archive()) }
        expectLimit(BackupLimit.ENTRY_COUNT) { engine(limits = BackupLimits(entries = 1)).export(archive()) }
        expectLimit(BackupLimit.MANIFEST_SIZE) { engine(limits = BackupLimits(manifestBytes = 32)).export(archive()) }
    }

    @Test fun defaultLimitsAccommodateLargeDatabasesAndWorkspaces() {
        val limits = BackupLimits()
        assertTrue(limits.fileBytes >= 1024L * 1024 * 1024)
        assertTrue(limits.totalBytes >= 2L * 1024 * 1024 * 1024)
        assertTrue(limits.entries >= 20_000)
        assertTrue(limits.manifestBytes >= 8 * 1024 * 1024)
    }

    @Test fun failureMidReplacementRestoresEveryOriginalAndRemovesNewFiles() {
        seed(); engine().export(archive())
        file("private/theme.json", "original config")
        file("workspace/a/note.txt", "original workspace")
        file("workspace/extra", "original extra")
        File(root, "scripts/tool.py").delete()
        val failing = engine(fault = { if (it == 2) throw IllegalStateException("injected rename failure") })
        try { failing.restore(archive(), BackupSection.entries.toSet()); fail() } catch (_: IllegalStateException) { }
        assertEquals("original config", File(root, "private/theme.json").readText())
        assertEquals("original workspace", File(root, "workspace/a/note.txt").readText())
        assertEquals("original extra", File(root, "workspace/extra").readText())
        assertFalse(File(root, "scripts/tool.py").exists())
        assertTrue(root.walkTopDown().none { ".backup-ready-" in it.name || ".backup-rollback-" in it.name || it.name == "restore-journal" })
    }

    @Test fun symlinksAreNotExportedAndRestoreRejectsSymlinkedParents() {
        seed()
        val outside = temporary.newFolder("outside")
        File(outside, "private.txt").writeText("outside secret")
        try { Files.createSymbolicLink(File(root, "workspace/linked").toPath(), outside.toPath()) }
        catch (_: java.nio.file.FileSystemException) { org.junit.Assume.assumeTrue("Host cannot create symlinks", false) }
        engine().export(archive())
        assertTrue(engine().inspect(archive()).manifest.files.none { "linked" in it.path })
        File(root, "workspace/a/note.txt").delete(); File(root, "workspace/a").delete()
        Files.createSymbolicLink(File(root, "workspace/a").toPath(), outside.toPath())
        expectRejected { engine().restore(archive(), setOf(BackupSection.WORKSPACE)) }
        assertEquals("outside secret", File(outside, "private.txt").readText())
    }

    @Test fun coldRecoveryReplaysInterruptedTransactionAndIsIdempotent() {
        seed()
        val existing = File(root, "private/theme.json").toPath()
        val ready = existing.resolveSibling(".theme.json.backup-ready-interrupted")
        val rollback = existing.resolveSibling(".theme.json.backup-rollback-interrupted")
        Files.move(existing, rollback)
        Files.writeString(existing, "partially installed")
        val added = File(root, "workspace/new.txt").toPath()
        val newReady = added.resolveSibling(".new.txt.backup-ready-interrupted")
        val newRollback = added.resolveSibling(".new.txt.backup-rollback-interrupted")
        Files.writeString(added, "new data before commit")
        file("temporary/restore-journal", listOf(
            "$existing\t$ready\t$rollback\ttrue\tfalse",
            "$added\t$newReady\t$newRollback\tfalse\tfalse",
        ).joinToString("\n"))
        engine().recoverInterruptedRestore()
        engine().recoverInterruptedRestore()
        assertEquals("{\"mode\":\"DARK\"}", existing.toFile().readText())
        assertFalse(Files.exists(added)); assertFalse(Files.exists(rollback))
        assertFalse(File(root, "temporary/restore-journal").exists())
    }

    @Test fun unreadableWorkspaceEntryIsSkippedAndReportedInsteadOfFailingTheBackup() {
        seed()
        val secret = file("workspace/powerapk/sign.p12", "topsecret")
        secret.setReadable(false, false)
        try {
            // Containers running as root ignore file mode bits, so nothing to assert there.
            org.junit.Assume.assumeFalse("file mode bits not enforced", Files.isReadable(secret.toPath()))
            val preview = engine().export(archive())
            assertEquals(listOf("workspace/powerapk/sign.p12"), preview.skipped)
            assertFalse(preview.manifest.files.any { it.path.endsWith("sign.p12") })
            assertTrue(preview.manifest.files.any { it.path == "workspace/a/note.txt" })
            ZipFile(archive()).use { zip ->
                assertNull(zip.getEntry("workspace/powerapk/sign.p12"))
                assertNotNull(zip.getEntry("workspace/a/note.txt"))
            }
            // A fresh engine still restores the archive: skipped files never poison inspection.
            assertTrue(engine().inspect(archive()).sections.contains(BackupSection.WORKSPACE))
        } finally {
            secret.setReadable(true, false)
        }
    }

    @Test fun unreadableWorkspaceFileIsReadThroughRootInsteadOfSkipped() {
        seed()
        val secret = file("workspace/powerapk/sign.p12", "topsecret")
        secret.setReadable(false, false)
        try {
            org.junit.Assume.assumeFalse("file mode bits not enforced", Files.isReadable(secret.toPath()))
            val rootAccess = object : BackupRootAccess {
                override fun copyFile(source: String, destination: java.nio.file.Path, limit: Long): Boolean {
                    if (!source.endsWith("/workspace/powerapk/sign.p12")) return false
                    Files.writeString(destination, "topsecret")
                    return true
                }
                override fun listFiles(directory: String, maximum: Int): List<String>? = null
            }
            val preview = engine(rootAccess = rootAccess).export(archive())
            assertTrue(preview.skipped.isEmpty())
            assertEquals(listOf("workspace/powerapk/sign.p12"), preview.elevated)
            assertTrue(preview.manifest.files.any { it.path == "workspace/powerapk/sign.p12" })
            ZipFile(archive()).use { zip ->
                val entry = zip.getEntry("workspace/powerapk/sign.p12")
                assertNotNull(entry)
                assertEquals("topsecret", zip.getInputStream(entry).use { it.readBytes().decodeToString() })
            }
        } finally {
            secret.setReadable(true, false)
        }
    }

    @Test fun unreadableWorkspaceDirectoryIsEnumeratedAndReadThroughRoot() {
        seed()
        val locked = File(root, "workspace/powerapk").apply { mkdirs() }
        val secret = File(locked, "sign.p12").apply { writeText("topsecret") }
        locked.setReadable(false, false); locked.setExecutable(false, false)
        try {
            org.junit.Assume.assumeFalse("file mode bits not enforced", Files.isReadable(secret.toPath()))
            val rootAccess = object : BackupRootAccess {
                override fun copyFile(source: String, destination: java.nio.file.Path, limit: Long): Boolean {
                    if (source != secret.absolutePath) return false
                    Files.writeString(destination, "topsecret")
                    return true
                }
                override fun listFiles(directory: String, maximum: Int): List<String>? =
                    if (directory == locked.absolutePath) listOf("sign.p12") else null
            }
            val preview = engine(rootAccess = rootAccess).export(archive())
            assertTrue(preview.skipped.isEmpty())
            assertEquals(listOf("workspace/powerapk/sign.p12"), preview.elevated)
            assertTrue(preview.manifest.files.any { it.path == "workspace/powerapk/sign.p12" })
            assertTrue(preview.manifest.files.any { it.path == "workspace/a/note.txt" })
            ZipFile(archive()).use { zip ->
                val entry = zip.getEntry("workspace/powerapk/sign.p12")
                assertNotNull(entry)
                assertEquals("topsecret", zip.getInputStream(entry).use { it.readBytes().decodeToString() })
            }
        } finally {
            locked.setReadable(true, false); locked.setExecutable(true, false)
        }
    }
}
