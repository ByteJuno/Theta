package io.github.bytejuno.thetacore.backup

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

class AutoBackupTest {

    @Test fun codecAndStoreRoundTripAndRecoverFromCorruption() = runBlocking {
        val initial = AutoBackupSettings(
            enabled = true,
            treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
            folderLabel = "Backups",
            interval = AutoBackupInterval.EVERY_3_DAYS,
            retentionCount = 10,
            sections = setOf(BackupSection.CONFIG, BackupSection.SESSIONS_AND_MEMORY),
            lastRunAtMs = 1_760_000_000_000L,
            lastSuccess = true,
            lastFileName = "theta-auto-backup-20261226-010203.zip",
            lastError = null,
        )
        assertTrue(initial.isReadyToSchedule)
        val encoded = AutoBackupCodec.encode(initial)
        val decoded = AutoBackupCodec.decode(encoded)
        assertEquals(initial, decoded)

        // Normalization clamps out-of-range retention and empty sections.
        val messy = AutoBackupSettings(enabled = true, treeUri = "   ", retentionCount = 999, sections = emptySet()).normalized()
        assertNull(messy.treeUri)
        assertFalse(messy.isReadyToSchedule)
        assertEquals(MAX_AUTO_BACKUP_RETENTION, messy.retentionCount)
        assertEquals(BackupSection.entries.toSet(), messy.sections)

        val dir = Files.createTempDirectory("auto-backup-store").toFile()
        try {
            val store = AutoBackupStore(dir)
            store.update { initial }
            assertEquals(initial, store.read())

            // Corrupt file fails closed to safe defaults on a fresh store path.
            val corruptDir = Files.createTempDirectory("auto-backup-corrupt").toFile()
            try {
                File(corruptDir, "auto-backup.json").writeText("{not-valid-json")
                val recovered = AutoBackupStore(corruptDir).read()
                assertFalse(recovered.enabled)
                assertNull(recovered.treeUri)
                assertEquals(DEFAULT_AUTO_BACKUP_RETENTION, recovered.retentionCount)
            } finally {
                corruptDir.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun failureCodesPreserveTypedBackupLimitReasons() {
        assertEquals(BackupLimit.FILE_SIZE.code, autoBackupFailureCode(BackupLimitException(BackupLimit.FILE_SIZE)))
        assertEquals(BackupLimit.TOTAL_SIZE.code, autoBackupFailureCode(BackupLimitException(BackupLimit.TOTAL_SIZE)))
        assertEquals(BackupLimit.ENTRY_COUNT.code, autoBackupFailureCode(BackupLimitException(BackupLimit.ENTRY_COUNT)))
        assertEquals(BackupLimit.MANIFEST_SIZE.code, autoBackupFailureCode(BackupLimitException(BackupLimit.MANIFEST_SIZE)))
        assertEquals("IllegalStateException", autoBackupFailureCode(IllegalStateException("boom")))
    }

    @Test fun filenameFormattingAndRetentionPruningNeverTouchManualBackups() {
        val ts = Instant.parse("2026-12-26T02:03:04Z").toEpochMilli()
        val name = formatAutoBackupFileName(ts)
        assertEquals("theta-auto-backup-20261226-020304.zip", name)
        assertTrue(isAutoBackupFileName(name))
        assertFalse(isAutoBackupFileName("theta-backup-1700000000000.zip"))
        assertFalse(isAutoBackupFileName("notes.txt"))
        assertFalse(isAutoBackupFileName("theta-auto-backup-20261226-020304.tmp"))

        val files = listOf(
            AutoBackupFileEntry("d1", "theta-auto-backup-20261220-010000.zip", 1000L),
            AutoBackupFileEntry("d2", "theta-auto-backup-20261221-010000.zip", 2000L),
            AutoBackupFileEntry("d3", "theta-auto-backup-20261222-010000.zip", 3000L),
            AutoBackupFileEntry("d4", "theta-auto-backup-20261223-010000.zip", 4000L),
            AutoBackupFileEntry("manual", "theta-backup-1700000000000.zip", 500L),
            AutoBackupFileEntry("other", "important-doc.zip", 100L),
        )
        val pruned = selectAutoBackupFilesToPrune(files, retentionCount = 2)
        assertEquals(listOf("d2", "d1"), pruned.map { it.documentId })

        // Tie-breaker by descending displayName when timestamps match.
        val tied = listOf(
            AutoBackupFileEntry("t1", "theta-auto-backup-20261226-010000.zip", 5000L),
            AutoBackupFileEntry("t2", "theta-auto-backup-20261226-020000.zip", 5000L),
            AutoBackupFileEntry("t3", "theta-auto-backup-20261226-030000.zip", 5000L),
        )
        val tiedPruned = selectAutoBackupFilesToPrune(tied, retentionCount = 1)
        assertEquals(listOf("t2", "t1"), tiedPruned.map { it.documentId })
    }

    @Test fun unreadableSourceFailureCodeAndSkippedNoticeRoundTrip() {
        assertEquals(
            AUTO_BACKUP_ERR_UNREADABLE,
            autoBackupFailureCode(java.nio.file.AccessDeniedException("workspace/powerapk/sign.p12")),
        )
        val settings = AutoBackupSettings(
            enabled = true,
            treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2Ftheta",
            lastRunAtMs = 1_760_000_000_000L,
            lastSuccess = true,
            lastFileName = "theta-auto-backup-20261228-040223.zip",
            lastSkippedCount = 2,
            lastSkippedPath = "workspace/powerapk/sign.p12",
            lastRootCount = 1,
        )
        val encoded = AutoBackupCodec.encode(settings)
        assertTrue(encoded.toString(Charsets.UTF_8).contains("\"lastSkippedCount\":2"))
        assertTrue(encoded.toString(Charsets.UTF_8).contains("\"lastRootCount\":1"))
        assertEquals(settings, AutoBackupCodec.decode(encoded))

        // Configs written before the skipped-file fields existed still decode cleanly.
        val legacy = AutoBackupCodec.decode(
            "{\"version\":1,\"enabled\":true,\"treeUri\":\"content://tree/x\"}".toByteArray()
        )
        assertNull(legacy.lastSkippedCount)
        assertNull(legacy.lastSkippedPath)
        assertNull(legacy.lastRootCount)

        // Blank/zero values are dropped instead of being persisted.
        val cleared = AutoBackupSettings(lastSkippedCount = 0, lastSkippedPath = "   ", lastRootCount = 0).normalized()
        assertNull(cleared.lastSkippedCount)
        assertNull(cleared.lastSkippedPath)
        assertNull(cleared.lastRootCount)
    }
}
