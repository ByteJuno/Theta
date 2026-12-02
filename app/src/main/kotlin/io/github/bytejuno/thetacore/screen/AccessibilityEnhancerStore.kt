package io.github.bytejuno.thetacore.screen

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class AccessibilityEnhancerStore(directory: File) {
    private val root = directory.toPath().toAbsolutePath().normalize()
    private val file = root.resolve(FILE_NAME)
    private val shared = synchronized(states) { states.getOrPut(file.toString()) { State() } }
    val enabled = shared.enabled.asStateFlow()

    fun stopAutomatically() = synchronized(shared) {
        shared.stopped = true
        shared.enabled.value = false
    }

    fun load(): Boolean = synchronized(shared) {
        val value = try {
            checkPaths()
            if (Files.notExists(file, NOFOLLOW_LINKS)) false else {
                val bytes = ByteArray(65)
                val count = Files.newInputStream(file, NOFOLLOW_LINKS).use { stream ->
                    var size = 0
                    while (size < bytes.size) {
                        val read = stream.read(bytes, size, bytes.size - size)
                        if (read < 0) break
                        size += read
                    }
                    size
                }
                bytes.decodeToString(0, count) == "{\"keepAliveEnabled\":true}\n"
            }
        } catch (_: Exception) { false }
        (value && !shared.stopped).also { shared.enabled.value = it }
    }

    fun setEnabled(value: Boolean) = synchronized(shared) {
        if (!value) stopAutomatically()
        checkPaths()
        Files.createDirectories(root)
        val temp = root.resolve(FILE_NAME + "-" + UUID.randomUUID() + ".tmp")
        try {
            FileChannel.open(temp, WRITE, CREATE_NEW, NOFOLLOW_LINKS).use { channel ->
                val bytes = ByteBuffer.wrap("{\"keepAliveEnabled\":$value}\n".toByteArray())
                while (bytes.hasRemaining()) channel.write(bytes)
                channel.force(true)
            }
            checkPaths()
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
            shared.stopped = !value
            shared.enabled.value = value
        } finally { Files.deleteIfExists(temp) }
    }

    private fun checkPaths() {
        if (!(Files.notExists(root, NOFOLLOW_LINKS) || Files.isDirectory(root, NOFOLLOW_LINKS)) ||
            !(Files.notExists(file, NOFOLLOW_LINKS) || Files.isRegularFile(file, NOFOLLOW_LINKS)))
            throw IOException("Accessibility preference path unavailable")
    }

    private class State {
        val enabled = MutableStateFlow(false)
        var stopped = false
    }
    companion object {
        internal const val FILE_NAME = "accessibility-enhancer.json"
        private val states = mutableMapOf<String, State>()
    }
}
