package io.github.bytejuno.thetacore.backup

import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupSourceReaderTest {
    @get:Rule val temporary = TemporaryFolder()
    private val root get() = temporary.root.toPath()
    private val denied = AccessDeniedException("locked", null, "app uid denied")

    private fun fakeRoot(content: String, succeed: Boolean = true) = object : BackupRootAccess {
        override fun copyFile(source: String, destination: Path, limit: Long): Boolean {
            if (!succeed) return false
            Files.newOutputStream(destination, CREATE_NEW).use { it.write(content.toByteArray()) }
            return true
        }

        override fun listFiles(directory: String, maximum: Int): List<String>? = emptyList()
    }

    @Test fun readableSourceNeverTouchesRoot() {
        val destination = root.resolve("stage/app")
        Files.createDirectories(destination.parent)
        val reader = BackupSourceReader(BackupLimits(), fakeRoot("unused")) { _, out ->
            Files.newOutputStream(out, CREATE_NEW).use { it.write("app".toByteArray()) }
        }
        assertEquals(BackupSourceRead.APP, reader.read(root.resolve("workspace/a.txt"), destination))
        assertEquals("app", Files.readString(destination))
    }

    @Test fun deniedSourceIsStreamedThroughRootSoTheArchiveStaysComplete() {
        val destination = root.resolve("stage/root")
        Files.createDirectories(destination.parent)
        val reader = BackupSourceReader(BackupLimits(), fakeRoot("root-read")) { _, _ -> throw denied }
        assertEquals(BackupSourceRead.ROOT, reader.read(root.resolve("workspace/powerapk/pass"), destination))
        assertEquals("root-read", Files.readString(destination))
    }

    @Test fun deniedSourceIsSkippedOnlyWhenRootIsMissingOrRefuses() {
        val destination = root.resolve("stage/skip")
        Files.createDirectories(destination.parent)
        val noRoot = BackupSourceReader(BackupLimits(), null) { _, _ -> throw denied }
        assertEquals(BackupSourceRead.SKIPPED, noRoot.read(root.resolve("workspace/a.txt"), destination))
        assertFalse(Files.exists(destination))

        val refused = BackupSourceReader(BackupLimits(), fakeRoot("", succeed = false)) { _, out ->
            Files.newOutputStream(out, CREATE_NEW).use { it.write("partial".toByteArray()) }
            throw denied
        }
        assertEquals(BackupSourceRead.SKIPPED, refused.read(root.resolve("workspace/a.txt"), destination))
        assertFalse("partial staging file must be removed", Files.exists(destination))
    }
}
