package io.github.bytejuno.thetacore.backup

import io.github.bytejuno.thetacore.root.rootProcessEnvironment
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Reads backup sources the app uid is denied by running a short-lived root command.
 *
 * Only consulted after a real AccessDeniedException, so a device without root never sees a `su`
 * request during a backup, and a device with root keeps those files in the archive instead of
 * dropping them.
 */
internal interface BackupRootAccess {
    /** Streams [source] into a new [destination] file; false when root is unavailable or refused. */
    fun copyFile(source: String, destination: Path, limit: Long): Boolean

    /** Regular files below the unreadable [directory] as `/`-separated relative paths; null when root failed. */
    fun listFiles(directory: String, maximum: Int): List<String>?
}

/** `su` backed reader. Constructed from AndroidBackup so JVM tests stay free of Android APIs. */
internal class SuBackupAccess(private val timeoutSeconds: Long = 120) : BackupRootAccess {
    override fun copyFile(source: String, destination: Path, limit: Long): Boolean {
        val process = start("exec /system/bin/cat ${quote(source)}") ?: return false
        armTimeout(process)
        try {
            process.inputStream.use { input ->
                Files.newOutputStream(destination, CREATE_NEW).use { output ->
                    try {
                        BackupEngine.boundedCopy(input, output, limit)
                    } catch (_: IllegalArgumentException) {
                        process.destroyForcibly()
                        Files.deleteIfExists(destination)
                        throw BackupLimitException(BackupLimit.FILE_SIZE)
                    }
                }
            }
            if (!process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0) {
                process.destroyForcibly()
                Files.deleteIfExists(destination)
                return false
            }
            return true
        } catch (error: IOException) {
            process.destroyForcibly()
            Files.deleteIfExists(destination)
            return false
        }
    }

    override fun listFiles(directory: String, maximum: Int): List<String>? {
        val process = start("exec /system/bin/find ${quote(directory)} -type f -print0") ?: return null
        armTimeout(process)
        try {
            val bytes = process.inputStream.use { it.readNBytes(LIST_LIMIT_BYTES + 1) }
            if (bytes.size > LIST_LIMIT_BYTES || !process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0) {
                process.destroyForcibly()
                return null
            }
            val prefix = directory.trimEnd('/') + "/"
            val paths = bytes.toString(Charsets.UTF_8).split('\u0000').filter { it.isNotEmpty() }
            if (paths.size > maximum) return null
            return paths.map { path ->
                if (!path.startsWith(prefix)) return null
                path.removePrefix(prefix)
            }
        } catch (error: IOException) {
            process.destroyForcibly()
            return null
        }
    }

    private fun start(command: String): Process? = try {
        ProcessBuilder("su", "-c", command).apply {
            environment().clear()
            environment().putAll(rootProcessEnvironment())
            redirectInput(File("/dev/null"))
            redirectError(File("/dev/null"))
        }.start()
    } catch (_: IOException) {
        null
    }

    /** A pending root approval prompt must never stall a scheduled backup forever. */
    private fun armTimeout(process: Process) {
        thread(isDaemon = true, name = "backup-root-timeout") {
            try {
                if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) process.destroyForcibly()
            } catch (_: InterruptedException) {
                process.destroyForcibly()
            }
        }
    }

    private fun quote(value: String) = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        const val LIST_LIMIT_BYTES = 4 * 1024 * 1024
    }
}
