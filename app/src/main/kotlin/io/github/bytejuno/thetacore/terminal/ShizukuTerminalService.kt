package io.github.bytejuno.thetacore.terminal

import android.os.Binder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.system.exitProcess

internal const val SHIZUKU_TERMINAL_TOKEN = "io.github.bytejuno.theta.ShizukuTerminal"
internal const val SHIZUKU_TERMINAL_OPEN = 1
internal const val SHIZUKU_TERMINAL_DESTROY = 16777115

/**
 * Non-daemon Shizuku UserService executing commands under ADB shell (UID 2000)
 * inside a POSIX process-group supervisor.
 */
@Keep
class ShizukuTerminalService : Binder() {
    private val opened = AtomicBoolean()
    private val created = android.os.SystemClock.elapsedRealtime()

    init {
        thread(isDaemon = true, name = "theta-shizuku-term-watch") {
            while (!opened.get()) {
                if (android.os.SystemClock.elapsedRealtime() - created > 30_000L) exitProcess(0)
                Thread.sleep(1000)
            }
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == SHIZUKU_TERMINAL_DESTROY) exitProcess(0)
        if (code != SHIZUKU_TERMINAL_OPEN) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(SHIZUKU_TERMINAL_TOKEN)
        check(opened.compareAndSet(false, true))
        val command = requireNotNull(data.readString())
        val workDir = data.readString()
        val stdoutPipe = requireNotNull(data.readTypedObject(ParcelFileDescriptor.CREATOR))
        val stderrPipe = requireNotNull(data.readTypedObject(ParcelFileDescriptor.CREATOR))
        val controlPipe = requireNotNull(data.readTypedObject(ParcelFileDescriptor.CREATOR))
        val exitPipe = requireNotNull(data.readTypedObject(ParcelFileDescriptor.CREATOR))

        thread(name = "theta-shizuku-term-exec") {
            var exitCode = 125
            try {
                val scratch = File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp", "theta-shizuku-term")
                scratch.mkdirs()
                val dir = java.nio.file.Files.createTempDirectory(scratch.toPath(), "run-").toFile()
                try {
                    val shell = if (File("/system/bin/sh").exists()) "/system/bin/sh" else "/bin/sh"
                    val script = buildPosixSupervisorScript(
                        command = command,
                        receiptDir = dir,
                        workingDirectory = workDir,
                        interactive = false,
                        shellPath = shell,
                    )
                    val process = ProcessBuilder(shell, "-c", script).start()
                    val outThread = thread(isDaemon = true) {
                        runCatching {
                            ParcelFileDescriptor.AutoCloseOutputStream(stdoutPipe).use { sink ->
                                process.inputStream.copyTo(sink)
                            }
                        }
                    }
                    val errThread = thread(isDaemon = true) {
                        runCatching {
                            ParcelFileDescriptor.AutoCloseOutputStream(stderrPipe).use { sink ->
                                process.errorStream.copyTo(sink)
                            }
                        }
                    }
                    val ctrlThread = thread(isDaemon = true) {
                        runCatching {
                            ParcelFileDescriptor.AutoCloseInputStream(controlPipe).use { ctrl ->
                                ctrl.read()
                            }
                        }
                        runCatching { File(dir, "stop").writeText("stop") }
                        runCatching { process.outputStream.close() }
                    }
                    process.waitFor()
                    outThread.join(3_000)
                    errThread.join(3_000)
                    ctrlThread.interrupt()
                    exitCode = File(dir, "code").takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
                        ?: process.exitValue()
                } finally {
                    runCatching { dir.deleteRecursively() }
                }
            } catch (_: Throwable) {
                exitCode = 125
            } finally {
                runCatching {
                    DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(exitPipe)).use { out ->
                        out.writeInt(exitCode)
                        out.flush()
                    }
                }
                exitProcess(0)
            }
        }
        reply?.writeNoException()
        return true
    }
}
