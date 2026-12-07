package io.github.bytejuno.thetacore.root

import java.io.File
import java.io.IOException
import kotlinx.coroutines.*

/** The marker records an explicit observation. It cannot make a fresh process ready. */
internal class ScreenRootConfirmation(
    private val identity: suspend (File) -> Boolean,
) {
    private var flight: CompletableDeferred<Boolean>? = null
    private fun marker(directory: File) = File(directory, "root-previously-confirmed")
    fun hasMarker(directory: File): Boolean = marker(directory).isFile

    @Synchronized
    fun record(directory: File, confirmed: Boolean, publish: (Boolean) -> Unit = {}) {
        try {
            if (confirmed) marker(directory).createNewFile() else marker(directory).delete()
        } catch (_: IOException) { /* In-memory readiness still works when storage is unavailable. */ }
        publish(confirmed)
    }

    suspend fun confirm(directory: File, ready: () -> Boolean, confirmed: () -> Unit,
        permitted: suspend () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        if (ready()) return@withContext true
        if (!marker(directory).isFile || !permitted()) return@withContext false
        val mine = CompletableDeferred<Boolean>()
        val active = synchronized(this@ScreenRootConfirmation) { flight ?: mine.also { flight = it } }
        if (active !== mine) return@withContext active.await()
        var success = false
        try {
            // An explicit negative observation must not be overwritten by an older check.
            success = ready() || (marker(directory).isFile && identity(directory) &&
                synchronized(this@ScreenRootConfirmation) {
                    marker(directory).isFile.also { if (it) confirmed() }
                })
            success
        } finally {
            synchronized(this@ScreenRootConfirmation) {
                mine.complete(success)
                flight = null
            }
        }
    }
}

/** This client can only print its UID. It never receives the screen action or caller input. */
internal class RootIdentityCheck(
    private val timeoutMs: Long = 3_000,
    private val start: (File) -> Process = { output ->
        ProcessBuilder("su", "-c", "exec /system/bin/id -u").apply {
            environment().clear()
            environment().putAll(rootProcessEnvironment())
            redirectInput(File("/dev/null"))
            redirectError(File("/dev/null"))
            redirectOutput(output)
        }.start()
    },
) {
    suspend fun check(directory: File): Boolean {
        return try {
            val output = File.createTempFile("uid-", ".tmp", directory)
            try {
                currentCoroutineContext().ensureActive()
                val process = start(output)
                try {
                    withTimeoutOrNull(timeoutMs) {
                        while (process.isAlive) delay(20)
                        process.exitValue() == 0 && output.inputStream().use {
                            it.readNBytes(4).decodeToString() in setOf("0", "0\n", "0\r\n")
                        }
                    } ?: false
                } finally {
                    if (process.isAlive) {
                        withContext(NonCancellable + Dispatchers.IO) {
                            process.destroyForcibly()
                            while (process.isAlive) delay(20)
                        }
                    }
                }
            } finally {
                output.delete()
            }
        } catch (_: IOException) { false }
    }
}
