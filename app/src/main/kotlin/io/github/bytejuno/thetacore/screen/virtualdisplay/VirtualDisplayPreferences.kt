package io.github.bytejuno.thetacore.screen.virtualdisplay

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.*
import java.nio.file.StandardOpenOption.*
import java.util.UUID

/** This single boolean has no migration/backup format. Never follows a persisted link. */
internal class VirtualDisplayPreferences(private val root: Path) {
    private val file = root.resolve("virtual-display.preference")
    @Synchronized fun read(): Boolean = try {
        check(Files.isDirectory(root, NOFOLLOW_LINKS))
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) false else
            Files.newInputStream(file, READ, NOFOLLOW_LINKS).use { it.readNBytes(8).contentEquals("true\n".toByteArray()) }
    } catch (_: Exception) { false }

    @Synchronized fun write(enabled: Boolean) {
        check(Files.isDirectory(root, NOFOLLOW_LINKS))
        check(Files.notExists(file, NOFOLLOW_LINKS) || Files.isRegularFile(file, NOFOLLOW_LINKS))
        val temp = root.resolve("virtual-display.${UUID.randomUUID()}.tmp")
        try {
            FileChannel.open(temp, WRITE, CREATE_NEW, NOFOLLOW_LINKS).use {
                val bytes = ByteBuffer.wrap("$enabled\n".toByteArray())
                while (bytes.hasRemaining()) it.write(bytes)
                it.force(true)
            }
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
    }
}
