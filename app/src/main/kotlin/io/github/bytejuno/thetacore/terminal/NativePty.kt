package io.github.bytejuno.thetacore.terminal

import android.content.Context
import io.github.bytejuno.thetacore.root.rootProcessEnvironment
import io.github.bytejuno.thetacore.root.rootSupervisorScript
import io.github.bytejuno.thetacore.workspace.requireProjectDirectory
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.concurrent.thread

internal object NativePty {
    init { System.loadLibrary("theta_pty") }
    external fun spawn(block: ByteArray, supervised: Boolean, result: IntArray): Int
    external fun read(fd: Int, dst: ByteArray, timeout: Int): Int
    external fun write(fd: Int, src: ByteArray, offset: Int): Int
    external fun resize(fd: Int, cols: Int, rows: Int): Int
    external fun exitCode(pid: Int): Int
    external fun stop(fd: Int, pid: Int): Int
    external fun release(fd: Int): Int
}

internal class AndroidPtyBackend(private val app: Context) : LocalShellBackend {
    override fun start(spec: TerminalStartSpec): ManagedTerminalProcess {
        if (spec.requireExistingDirectory) requireProjectDirectory(spec.workingDirectory)
        else if (!spec.workingDirectory.exists()) spec.workingDirectory.mkdirs()
        val receipts = if (spec.privileged) Files.createTempDirectory(app.noBackupFilesDir.toPath(), "pty-").toFile() else null
        val command = if (receipts == null) spec.command else {
            val script = rootSupervisorScript(spec.command, receipts, interactive = true, pty = true)
            "exec su -c " + shellSingleQuote(script)
        }
        val environment = if (spec.privileged) rootProcessEnvironment() else {
            val home = File(app.noBackupFilesDir, "terminal-home").apply { mkdirs() }
            System.getenv() + mapOf(
                "HOME" to home.path, "TMPDIR" to app.cacheDir.path, "LANG" to "C.UTF-8",
                "TERM" to "xterm-256color", "COLORTERM" to "truecolor", "HISTFILE" to "/dev/null",
            ) + spec.environment
        }
        val fields = listOf(spec.workingDirectory.absolutePath, "/system/bin/sh", command) +
            environment.map { (key, value) -> "$key=$value" }
        require(fields.none { '\u0000' in it })
        val pair = IntArray(2)
        val error = NativePty.spawn(fields.joinToString("\u0000", postfix = "\u0000").toByteArray(), spec.privileged, pair)
        if (error != 0) {
            receipts?.delete()
            throw IOException("Cannot start PTY (errno $error)")
        }
        return PtyProcess(pair[0], pair[1], receipts)
    }
}

private class PtyProcess(private val fd: Int, private val pid: Int, private val receipts: File?) : ManagedTerminalProcess {
    private val lock = Any()
    private val queue = ArrayDeque<ByteArray>()
    private var queued = 0
    private var offset = 0
    private var reaped = false
    @Volatile private var stopped = false
    @Volatile override var exitCode: Int? = null
        private set
    override val isAlive get() = exitCode == null
    override val pty = PtySession(::enqueue, ::resize)

    // This process is private to the screen. No console tail goes to notifications or tools.
    override val outputTruncated = false
    override fun readStdout() = ""
    override fun readStderr() = ""
    override fun readCombinedOutput() = ""
    override fun writeStdin(data: ByteArray) { check(enqueue(data)) }

    init { thread(name = "theta-pty-$pid", isDaemon = true) { pump() } }

    private fun resize(cols: Int, rows: Int) = synchronized(lock) {
        if (!reaped && !stopped && cols in 2..1000 && rows in 1..1000) NativePty.resize(fd, cols, rows)
        Unit
    }

    private fun enqueue(bytes: ByteArray): Boolean = synchronized(lock) {
        if (stopped || reaped || bytes.size > TERMINAL_OUTPUT_BUFFER_BYTES - queued) return false
        if (bytes.isNotEmpty()) {
            queue.addLast(bytes)
            queued += bytes.size
            flushInput()
        }
        true
    }

    // fd is nonblocking. An incomplete paste is resumed in order by the pump.
    private fun flushInput() {
        while (queue.isNotEmpty()) {
            val bytes = queue.first()
            val n = NativePty.write(fd, bytes, offset)
            if (n <= 0) return
            offset += n
            queued -= n
            if (offset < bytes.size) return
            queue.removeFirst()
            offset = 0
        }
    }

    private fun pump() {
        val buffer = ByteArray(16384)
        var status: Int
        while (true) {
            val delay = synchronized(lock) {
                if (!stopped) flushInput()
                if (queue.isEmpty()) 100 else 5
            }
            if (stopped || pty.output.awaitSpace(buffer.size)) {
                val n = NativePty.read(fd, buffer, delay)
                if (n > 0) pty.output.append(buffer, n)
                if (n < 0) Thread.sleep(10)
            }
            status = synchronized(lock) {
                NativePty.exitCode(pid).also { if (it >= 0) reaped = true }
            }
            if (status >= 0) break
        }
        // Drain the last write after waitpid, without waiting forever on inherited slaves.
        for (i in 0 until 32) {
            val n = NativePty.read(fd, buffer, 0)
            if (n <= 0) break
            pty.output.append(buffer, n)
        }
        NativePty.release(fd)
        queue.clear()
        if (receipts != null) {
            // An su client exiting is not proof that a daemon-owned chroot exited.
            // Keep the Linux lease until the same cleanup receipt as the pipe backend.
            if (File(receipts, "launched").exists()) {
                while (!confirmed(receipts, "clean") && !confirmed(receipts, "not-started")) Thread.sleep(100)
            }
            status = runCatching { File(receipts, "code").readText().trim().toInt() }.getOrDefault(status)
            receipts.listFiles()?.forEach { it.delete() }
            receipts.delete()
        }
        pty.output.finish()
        exitCode = status
    }

    private fun confirmed(directory: File, name: String) = runCatching {
        File(directory, name).readText().trim() == name
    }.getOrDefault(false)

    override fun requestStop() {
        synchronized(lock) {
            if (stopped || reaped) return
            stopped = true
            if (receipts != null) File(receipts, "stop").writeText("stop")
            else NativePty.stop(fd, pid)
        }
        pty.output.foreground(false)
    }

    override fun close() = requestStop()
}
