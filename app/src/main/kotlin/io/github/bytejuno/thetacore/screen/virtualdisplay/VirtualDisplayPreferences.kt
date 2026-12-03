package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.util.AtomicFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** This single boolean has no migration/backup format. Never follows a persisted link. */
internal class VirtualDisplayPreferences(private val root: Path) {
    private val file = root.resolve("virtual-display.preference")
    private val atomic = AtomicFile(file.toFile())
    private val pending = root.resolve("virtual-display.preference.new")
    private val backup = root.resolve("virtual-display.preference.bak")
    @Synchronized fun read(): Boolean = try {
        checkPaths()
        atomic.openRead().use { it.readNBytes(8).contentEquals("true\n".toByteArray()) }
    } catch (_: Exception) { false }

    @Synchronized fun write(enabled: Boolean) {
        checkPaths()
        val bytes = "$enabled\n".toByteArray()
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            checkPaths()
            atomic.finishWrite(stream)
            checkPaths()
            if (Files.exists(pending, NOFOLLOW_LINKS) ||
                !atomic.openRead().use { it.readNBytes(8) }.contentEquals(bytes))
                throw IOException("Virtual display preference commit failed")
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
    }
    private fun checkPaths() {
        check(Files.isDirectory(root, NOFOLLOW_LINKS))
        check(listOf(file, pending, backup).all {
            Files.notExists(it, NOFOLLOW_LINKS) || Files.isRegularFile(it, NOFOLLOW_LINKS)
        })
    }
}
