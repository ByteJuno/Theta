package io.github.bytejuno.thetacore.screen

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class AccessibilityEnhancerStore(directory: File) {
    private val root = directory.toPath().toAbsolutePath().normalize()
    private val file = root.resolve(FILE_NAME)
    private val atomicFile = AtomicFile(file.toFile())
    private val shared = synchronized(states) { states.getOrPut(file.toString()) { State() } }
    val enabled = shared.enabled.asStateFlow()
    val optOutPending = shared.optOutPending.asStateFlow()

    fun stopAutomatically() = synchronized(shared) {
        shared.stopped = true
        shared.optOutPending.value = true
        shared.enabled.value = false
    }

    fun load(): Boolean = synchronized(shared) {
        val value = try {
            checkPaths()
            if (Files.notExists(file, NOFOLLOW_LINKS) && Files.notExists(root.resolve("$FILE_NAME.bak"), NOFOLLOW_LINKS)) false else {
                val bytes = ByteArray(65)
                val count = atomicFile.openRead().use { stream ->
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
        val bytes = "{\"keepAliveEnabled\":$value}\n".toByteArray()
        val stream = atomicFile.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            checkPaths()
            atomicFile.finishWrite(stream)
            checkPaths()
            if (Files.exists(root.resolve("$FILE_NAME.new"), NOFOLLOW_LINKS) ||
                !atomicFile.openRead().use { it.readNBytes(65) }.contentEquals(bytes))
                throw IOException("Accessibility preference commit failed")
            shared.stopped = !value
            shared.enabled.value = value
            shared.optOutPending.value = false
        } catch (failure: Exception) {
            atomicFile.failWrite(stream)
            throw failure
        }
    }

    private fun checkPaths() {
        if (!(Files.notExists(root, NOFOLLOW_LINKS) || Files.isDirectory(root, NOFOLLOW_LINKS)) ||
            listOf(file, root.resolve("$FILE_NAME.new"), root.resolve("$FILE_NAME.bak")).any {
                !(Files.notExists(it, NOFOLLOW_LINKS) || Files.isRegularFile(it, NOFOLLOW_LINKS))
            })
            throw IOException("Accessibility preference path unavailable")
    }

    private class State {
        val enabled = MutableStateFlow(false)
        val optOutPending = MutableStateFlow(false)
        var stopped = false
    }
    companion object {
        internal const val FILE_NAME = "accessibility-enhancer.json"
        private val states = mutableMapOf<String, State>()
    }
}
