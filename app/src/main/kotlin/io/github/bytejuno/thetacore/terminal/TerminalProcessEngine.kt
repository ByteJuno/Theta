package io.github.bytejuno.thetacore.terminal

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import io.github.bytejuno.thetacore.root.RootBridge
import io.github.bytejuno.thetacore.root.RootOutcome
import io.github.bytejuno.thetacore.screen.virtualdisplay.ShizukuAccess
import io.github.bytejuno.thetacore.sdk.LinuxEnvironmentInfo
import io.github.bytejuno.thetacore.sdk.TerminalBridge
import io.github.bytejuno.thetacore.sdk.TerminalExecRequest
import io.github.bytejuno.thetacore.sdk.TerminalExecResult
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.TerminalOutputChunk
import io.github.bytejuno.thetacore.sdk.TerminalSessionInfo
import io.github.bytejuno.thetacore.sdk.terminalExecResult
import io.github.bytejuno.thetacore.sdk.terminalOutputChunk
import io.github.bytejuno.thetacore.sdk.terminalSessionInfo
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

internal const val TERMINAL_OUTPUT_BUFFER_BYTES = 512 * 1024
internal const val TERMINAL_MAX_BG_SESSIONS = 16

internal data class TerminalStartSpec(
    val command: String,
    val mode: TerminalMode,
    val workingDirectory: File,
    val environment: Map<String, String>,
    val interactive: Boolean,
)

/** Managed process handle whose process group is guaranteed to be cleaned up on [requestStop]. */
internal interface ManagedTerminalProcess : AutoCloseable {
    val isAlive: Boolean
    val exitCode: Int?
    val outputTruncated: Boolean
    fun readStdout(): String
    fun readStderr(): String
    fun readCombinedOutput(): String
    fun writeStdin(data: ByteArray)
    fun requestStop()
    override fun close()
}

internal fun interface LocalShellBackend {
    fun start(spec: TerminalStartSpec): ManagedTerminalProcess
}

internal fun interface ShizukuCommandExecutor {
    suspend fun execute(command: String, workingDirectory: String?, timeoutMs: Long): TerminalExecResult
}

internal fun shellSingleQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

/**
 * Builds a POSIX process-group supervisor script:
 * - Creates a dedicated process group via `setsid` (when available) so every descendant shares one PGID.
 * - Writes the PGID to `$d/group` before executing the user command.
 * - On stop (`$d/stop` or stdin EOF in non-interactive mode), kills the entire process group with `kill -KILL -- -$group`
 *   and waits until `kill -0 -- -$group` confirms zero surviving descendants.
 */
internal fun buildPosixSupervisorScript(
    command: String,
    receiptDir: File,
    workingDirectory: String?,
    interactive: Boolean,
    shellPath: String = "/bin/sh",
): String {
    val dir = shellSingleQuote(receiptDir.absolutePath)
    val cdPrefix = workingDirectory?.takeIf { it.isNotBlank() }?.let {
        "cd ${shellSingleQuote(it)} || exit 126\n"
    } ?: ""
    val child = """
        d=$dir
        printf '%s' "${'$'}${'$'}" > "${'$'}d/group" || exit 125
        if [ -e "${'$'}d/stop" ]; then
            printf 125 > "${'$'}d/code"
            while [ ! -e "${'$'}d/done" ]; do sleep 0.05; done
            exit 125
        fi
        ${cdPrefix}${shellSingleQuote(shellPath)} -c "${'$'}1"
        printf '%s' "${'$'}?" > "${'$'}d/code"
        while [ ! -e "${'$'}d/done" ]; do sleep 0.05; done
    """.trimIndent()
    return """
        d=$dir
        [ -d "${'$'}d" ] || exit 125
        exec 3<&0
        if command -v setsid >/dev/null 2>&1; then
            setsid ${shellSingleQuote(shellPath)} -c ${shellSingleQuote(child)} theta-term ${shellSingleQuote(command)} ${if (interactive) "<&3" else "</dev/null"} &
        else
            ${shellSingleQuote(shellPath)} -c ${shellSingleQuote(child)} theta-term ${shellSingleQuote(command)} ${if (interactive) "<&3" else "</dev/null"} &
        fi
        launcher=${'$'}!
        ${if (!interactive) "( read -r _unused <&3; printf stop > \"${'$'}d/stop\" ) &\nwatcher=${'$'}!" else "watcher="}
        while [ ! -s "${'$'}d/group" ]; do
            if ! kill -0 "${'$'}launcher" 2>/dev/null; then
                wait "${'$'}launcher" 2>/dev/null
                [ -n "${'$'}watcher" ] && kill "${'$'}watcher" 2>/dev/null
                printf clean > "${'$'}d/clean"
                exit 125
            fi
            sleep 0.01
        done
        group=${'$'}(cat "${'$'}d/group")
        while [ ! -s "${'$'}d/code" ] && [ ! -e "${'$'}d/stop" ]; do
            if ! kill -0 "${'$'}launcher" 2>/dev/null; then
                break
            fi
            sleep 0.02
        done
        printf done > "${'$'}d/done"
        case "${'$'}group" in ''|*[!0-9]*) ;; *)
            kill -TERM -- -"${'$'}group" 2>/dev/null || kill -TERM "${'$'}group" 2>/dev/null
            sleep 0.05
            kill -KILL -- -"${'$'}group" 2>/dev/null || kill -KILL "${'$'}group" 2>/dev/null
            tries=0
            while kill -0 -- -"${'$'}group" 2>/dev/null && [ "${'$'}tries" -lt 100 ]; do
                sleep 0.02
                tries=${'$'}((tries + 1))
            done
        ;; esac
        wait "${'$'}launcher" 2>/dev/null
        [ -n "${'$'}watcher" ] && kill "${'$'}watcher" 2>/dev/null
        printf clean > "${'$'}d/clean"
    """.trimIndent()
}

internal class BoundedStreamCollector(
    stream: InputStream,
    private val combinedSink: CombinedOutputBuffer? = null,
    private val maxBytes: Int = TERMINAL_OUTPUT_BUFFER_BYTES,
) {
    private val bytes = ByteArrayOutputStream()
    @Volatile var truncated: Boolean = false
        private set

    val reader: Thread = thread(name = "theta-term-stream", isDaemon = true) {
        try {
            stream.use { input ->
                val buf = ByteArray(8_192)
                while (true) {
                    val count = input.read(buf)
                    if (count < 0) break
                    combinedSink?.append(buf, count)
                    synchronized(bytes) {
                        val keep = minOf(count, (maxBytes - bytes.size()).coerceAtLeast(0))
                        if (keep > 0) bytes.write(buf, 0, keep)
                        if (keep < count) truncated = true
                    }
                }
            }
        } catch (_: IOException) {
            // Stream closed on process termination.
        }
    }

    fun text(): String = synchronized(bytes) { bytes.toString(Charsets.UTF_8.name()) }
}

internal class CombinedOutputBuffer(private val maxBytes: Int = TERMINAL_OUTPUT_BUFFER_BYTES) {
    private val bytes = ByteArrayOutputStream()
    @Volatile var truncated: Boolean = false
        private set

    fun append(chunk: ByteArray, length: Int) {
        synchronized(bytes) {
            val keep = minOf(length, (maxBytes - bytes.size()).coerceAtLeast(0))
            if (keep > 0) bytes.write(chunk, 0, keep)
            if (keep < length) truncated = true
        }
    }

    fun text(): String = synchronized(bytes) { bytes.toString(Charsets.UTF_8.name()) }
}

/**
 * Default process-group managed local shell backend.
 * Uses POSIX `setsid` process-group supervision on Android/Linux, and falls back to `cmd.exe /c` on Windows JVMs.
 */
internal class PosixProcessGroupBackend(
    private val scratchDir: File,
) : LocalShellBackend {

    override fun start(spec: TerminalStartSpec): ManagedTerminalProcess {
        if (!spec.workingDirectory.exists()) spec.workingDirectory.mkdirs()
        val isWindows = System.getProperty("os.name", "").lowercase().contains("win")
        return if (isWindows) {
            startWindowsProcess(spec)
        } else {
            startPosixProcess(spec)
        }
    }

    private fun startPosixProcess(spec: TerminalStartSpec): ManagedTerminalProcess {
        if (!scratchDir.isDirectory && !scratchDir.mkdirs()) {
            throw IOException("Terminal scratch directory unavailable: ${scratchDir.absolutePath}")
        }
        val receiptDir = java.nio.file.Files.createTempDirectory(scratchDir.toPath(), "term-").toFile()
        val shellPath = when {
            File("/system/bin/sh").exists() -> "/system/bin/sh"
            File("/bin/sh").exists() -> "/bin/sh"
            else -> "sh"
        }
        val script = buildPosixSupervisorScript(
            command = spec.command,
            receiptDir = receiptDir,
            workingDirectory = spec.workingDirectory.absolutePath,
            interactive = spec.interactive,
            shellPath = shellPath,
        )
        val builder = ProcessBuilder(shellPath, "-c", script)
        builder.directory(spec.workingDirectory)
        builder.environment().putAll(spec.environment)
        val process = try {
            builder.start()
        } catch (error: IOException) {
            receiptDir.deleteRecursively()
            throw error
        }
        return PosixManagedProcess(process, receiptDir)
    }

    private fun startWindowsProcess(spec: TerminalStartSpec): ManagedTerminalProcess {
        val builder = ProcessBuilder("cmd.exe", "/c", spec.command)
        builder.directory(spec.workingDirectory)
        builder.environment().putAll(spec.environment)
        val process = builder.start()
        return DirectManagedProcess(process)
    }
}

private class PosixManagedProcess(
    private val process: Process,
    private val receiptDir: File,
) : ManagedTerminalProcess {
    private val combined = CombinedOutputBuffer()
    private val stdout = BoundedStreamCollector(process.inputStream, combined)
    private val stderr = BoundedStreamCollector(process.errorStream, combined)
    private val stdin: OutputStream = process.outputStream
    private val stopped = AtomicBoolean(false)

    private fun readReceipt(name: String): String? = runCatching {
        val f = File(receiptDir, name)
        if (f.isFile) f.readText(Charsets.UTF_8).trim() else null
    }.getOrNull()

    private val supervisorCleaned: Boolean
        get() = readReceipt("clean") == "clean"

    override val isAlive: Boolean
        get() = process.isAlive || stdout.reader.isAlive || stderr.reader.isAlive

    override val exitCode: Int?
        get() = readReceipt("code")?.toIntOrNull()
            ?: if (!process.isAlive) runCatching { process.exitValue() }.getOrNull() else null

    override val outputTruncated: Boolean
        get() = stdout.truncated || stderr.truncated || combined.truncated

    override fun readStdout(): String = stdout.text()
    override fun readStderr(): String = stderr.text()
    override fun readCombinedOutput(): String = combined.text()

    override fun writeStdin(data: ByteArray) {
        synchronized(stdin) {
            stdin.write(data)
            stdin.flush()
        }
    }

    override fun requestStop() {
        if (stopped.compareAndSet(false, true)) {
            runCatching { File(receiptDir, "stop").writeText("stop") }
            runCatching { stdin.close() }
            // Give the supervisor a brief moment to kill the entire PGID cleanly before forcing supervisor exit.
            thread(name = "theta-term-reap", isDaemon = true) {
                val deadline = System.nanoTime() + 1_500_000_000L
                while (!supervisorCleaned && process.isAlive && System.nanoTime() < deadline) {
                    Thread.sleep(20)
                }
                if (process.isAlive) {
                    runCatching { process.destroyForcibly() }
                }
            }
        }
    }

    override fun close() {
        requestStop()
        runCatching { stdin.close() }
        runCatching { receiptDir.deleteRecursively() }
    }
}

private class DirectManagedProcess(private val process: Process) : ManagedTerminalProcess {
    private val combined = CombinedOutputBuffer()
    private val stdout = BoundedStreamCollector(process.inputStream, combined)
    private val stderr = BoundedStreamCollector(process.errorStream, combined)
    private val stdin: OutputStream = process.outputStream

    override val isAlive: Boolean
        get() = process.isAlive || stdout.reader.isAlive || stderr.reader.isAlive

    override val exitCode: Int?
        get() = if (!process.isAlive) runCatching { process.exitValue() }.getOrNull() else null

    override val outputTruncated: Boolean
        get() = stdout.truncated || stderr.truncated || combined.truncated

    override fun readStdout(): String = stdout.text()
    override fun readStderr(): String = stderr.text()
    override fun readCombinedOutput(): String = combined.text()

    override fun writeStdin(data: ByteArray) {
        synchronized(stdin) {
            stdin.write(data)
            stdin.flush()
        }
    }

    override fun requestStop() {
        runCatching { stdin.close() }
        runCatching { process.destroyForcibly() }
    }

    override fun close() {
        requestStop()
    }
}

/** Executes commands via Shizuku UserService when Shizuku is running and granted. */
internal class AndroidShizukuCommandExecutor(private val context: Context) : ShizukuCommandExecutor {
    override suspend fun execute(command: String, workingDirectory: String?, timeoutMs: Long): TerminalExecResult {
        if (!ShizukuAccess.confirmed()) {
            return terminalExecResult(
                mode = TerminalMode.SHIZUKU,
                exitCode = null,
                error = "Shizuku is not running or permission has not been granted",
            )
        }
        val args = Shizuku.UserServiceArgs(ComponentName(context, ShizukuTerminalService::class.java))
            .daemon(false)
            .processNameSuffix("terminal_exec")
            .tag("term-" + UUID.randomUUID())
            .version(1)
        val connected = CompletableDeferred<IBinder>()
        val callback = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected.complete(binder)
            }
            override fun onServiceDisconnected(name: ComponentName) {
                connected.cancel()
            }
        }
        val stdoutPipe = ParcelFileDescriptor.createPipe()
        val stderrPipe = ParcelFileDescriptor.createPipe()
        val controlPipe = ParcelFileDescriptor.createPipe()
        val exitPipe = ParcelFileDescriptor.createPipe()
        var timedOut = false
        var cancelled = false
        try {
            withContext(Dispatchers.Main.immediate) { Shizuku.bindUserService(args, callback) }
            val binder = withTimeout(10_000L) { connected.await() }
            val req = Parcel.obtain()
            val rep = Parcel.obtain()
            try {
                req.writeInterfaceToken(SHIZUKU_TERMINAL_TOKEN)
                req.writeString(command)
                req.writeString(workingDirectory)
                req.writeTypedObject(stdoutPipe[1], 0)
                req.writeTypedObject(stderrPipe[1], 0)
                req.writeTypedObject(controlPipe[0], 0)
                req.writeTypedObject(exitPipe[1], 0)
                check(binder.transact(SHIZUKU_TERMINAL_OPEN, req, rep, 0))
                rep.readException()
            } finally {
                stdoutPipe[1].close()
                stderrPipe[1].close()
                controlPipe[0].close()
                exitPipe[1].close()
                req.recycle()
                rep.recycle()
            }
            val outCollector = BoundedStreamCollector(ParcelFileDescriptor.AutoCloseInputStream(stdoutPipe[0]))
            val errCollector = BoundedStreamCollector(ParcelFileDescriptor.AutoCloseInputStream(stderrPipe[0]))
            val exitDeferred = CompletableDeferred<Int?>()
            thread(isDaemon = true, name = "theta-shizuku-term-exit") {
                val code = runCatching {
                    DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(exitPipe[0])).use { it.readInt() }
                }.getOrNull()
                exitDeferred.complete(code)
            }
            val exitCode = try {
                withTimeout(timeoutMs) { exitDeferred.await() }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                timedOut = true
                runCatching { controlPipe[1].close() }
                null
            } catch (cancel: CancellationException) {
                cancelled = true
                runCatching { controlPipe[1].close() }
                throw cancel
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { controlPipe[1].close() }
                    outCollector.reader.join(2_000)
                    errCollector.reader.join(2_000)
                }
            }
            return terminalExecResult(
                mode = TerminalMode.SHIZUKU,
                exitCode = exitCode,
                stdout = outCollector.text(),
                stderr = errCollector.text(),
                timedOut = timedOut,
                cancelled = cancelled,
                truncated = outCollector.truncated || errCollector.truncated,
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            return terminalExecResult(
                mode = TerminalMode.SHIZUKU,
                exitCode = null,
                error = error.message ?: error.javaClass.simpleName,
            )
        } finally {
            withContext(NonCancellable) {
                runCatching { stdoutPipe[0].close() }
                runCatching { stdoutPipe[1].close() }
                runCatching { stderrPipe[0].close() }
                runCatching { stderrPipe[1].close() }
                runCatching { controlPipe[0].close() }
                runCatching { controlPipe[1].close() }
                runCatching { exitPipe[0].close() }
                runCatching { exitPipe[1].close() }
                runCatching { withContext(Dispatchers.Main.immediate) { Shizuku.unbindUserService(args, callback, true) } }
            }
        }
    }
}

private class ManagedBackgroundSession(
    val sessionId: String,
    val label: String?,
    val mode: TerminalMode,
    val workingDirectory: String,
    val startedAtMillis: Long,
    val process: ManagedTerminalProcess,
) {
    fun toInfo(): TerminalSessionInfo = terminalSessionInfo(
        sessionId = sessionId,
        label = label,
        mode = mode,
        workingDirectory = workingDirectory,
        running = process.isAlive,
        exitCode = process.exitCode,
        startedAtMillis = startedAtMillis,
    )
}

/**
 * Host implementation of [TerminalBridge] supporting:
 * - Foreground commands across [TerminalMode.SHELL], [TerminalMode.LINUX], [TerminalMode.ROOT], [TerminalMode.SHIZUKU]
 * - Process-group managed persistent background sessions
 * - Automatic process-group cleanup on timeout, coroutine cancellation, or crash-recovery suspension.
 */
internal class HostTerminalExecutor(
    private val defaultWorkingDirProvider: () -> File,
    private val localBackend: LocalShellBackend,
    private val linuxManager: LinuxEnvironmentManager,
    private val rootBridgeProvider: () -> RootBridge? = { null },
    private val shizukuExecutor: ShizukuCommandExecutor? = null,
    private val nowNanos: () -> Long = System::nanoTime,
) : TerminalBridge {

    private val sessions = ConcurrentHashMap<String, ManagedBackgroundSession>()
    private val mutableRecoverySuspended = MutableStateFlow(false)
    val recoverySuspended: StateFlow<Boolean> = mutableRecoverySuspended.asStateFlow()

    private val mutableActiveCount = MutableStateFlow(0)
    val activeSessionCount: StateFlow<Int> = mutableActiveCount.asStateFlow()

    fun setRecoverySuspended(suspended: Boolean) {
        mutableRecoverySuspended.value = suspended
        linuxManager.setRecoverySuspended(suspended)
        if (suspended) {
            stopAllSessionsBlocking()
        }
    }

    override suspend fun exec(request: TerminalExecRequest): TerminalExecResult {
        currentCoroutineContext().ensureActive()
        val workDir = resolveWorkingDirectory(request.workingDirectory)
        return when (request.mode) {
            TerminalMode.SHELL -> execLocal(request, workDir, extraEnv = emptyMap())
            TerminalMode.LINUX -> execLinux(request, workDir)
            TerminalMode.ROOT -> execRoot(request, workDir)
            TerminalMode.SHIZUKU -> execShizuku(request, workDir)
        }
    }

    private suspend fun execLinux(request: TerminalExecRequest, workDir: File): TerminalExecResult {
        if (mutableRecoverySuspended.value) {
            return terminalExecResult(
                mode = TerminalMode.LINUX,
                exitCode = null,
                error = "Linux environment is suspended in crash recovery mode",
            )
        }
        val envState = linuxManager.refresh()
        if (!envState.installed) {
            return terminalExecResult(
                mode = TerminalMode.LINUX,
                exitCode = null,
                error = "On-demand Linux environment is not installed. Install it from Settings -> Host Capabilities first.",
            )
        }
        val linuxEnv = linuxManager.buildEnvironmentOverrides(System.getenv("PATH"))
        return execLocal(request, workDir, extraEnv = linuxEnv)
    }

    private suspend fun execLocal(
        request: TerminalExecRequest,
        workDir: File,
        extraEnv: Map<String, String>,
    ): TerminalExecResult = withContext(Dispatchers.IO) {
        val mergedEnv = LinkedHashMap<String, String>(extraEnv).apply { putAll(request.environment) }
        val process = try {
            localBackend.start(
                TerminalStartSpec(
                    command = request.command,
                    mode = request.mode,
                    workingDirectory = workDir,
                    environment = mergedEnv,
                    interactive = false,
                ),
            )
        } catch (error: Exception) {
            return@withContext terminalExecResult(
                mode = request.mode,
                exitCode = null,
                error = error.message ?: error.javaClass.simpleName,
            )
        }
        var timedOut = false
        var cancelled = false
        val deadline = nowNanos() + request.timeoutMs * 1_000_000L
        try {
            while (process.isAlive) {
                currentCoroutineContext().ensureActive()
                if (nowNanos() >= deadline) {
                    timedOut = true
                    break
                }
                delay(15)
            }
        } catch (cancel: CancellationException) {
            cancelled = true
            throw cancel
        } finally {
            withContext(NonCancellable) {
                if (process.isAlive) {
                    process.requestStop()
                    val reapDeadline = nowNanos() + 2_000_000_000L
                    while (process.isAlive && nowNanos() < reapDeadline) {
                        delay(15)
                    }
                }
                process.close()
            }
        }
        terminalExecResult(
            mode = request.mode,
            exitCode = if (timedOut || cancelled) null else process.exitCode,
            stdout = process.readStdout(),
            stderr = process.readStderr(),
            timedOut = timedOut,
            cancelled = cancelled,
            truncated = process.outputTruncated,
        )
    }

    private suspend fun execRoot(request: TerminalExecRequest, workDir: File): TerminalExecResult {
        val bridge = rootBridgeProvider()
            ?: return terminalExecResult(
                mode = TerminalMode.ROOT,
                exitCode = null,
                error = "RootBridge is unavailable",
            )
        val wrappedCommand = buildString {
            append("cd ").append(shellSingleQuote(workDir.absolutePath)).append(" && ")
            request.environment.forEach { (k, v) ->
                if (ENV_KEY_PATTERN.matches(k)) {
                    append(k).append('=').append(shellSingleQuote(v)).append(' ')
                }
            }
            append(request.command)
        }
        val cappedTimeout = request.timeoutMs.coerceIn(1L, io.github.bytejuno.thetacore.root.ROOT_MAX_TIMEOUT_MS)
        val res = bridge.execute(wrappedCommand, cappedTimeout)
        val error = when (res.outcome) {
            RootOutcome.COMPLETED -> null
            RootOutcome.UNAVAILABLE -> "Root (su) is unavailable on this device"
            RootOutcome.DENIED -> "Root permission was denied"
            RootOutcome.START_FAILED -> "Failed to start root shell"
            RootOutcome.TIMED_OUT -> "Root command timed out"
            RootOutcome.CANCELLED -> "Root command cancelled"
        }
        return terminalExecResult(
            mode = TerminalMode.ROOT,
            exitCode = res.exitCode,
            stdout = res.stdout,
            stderr = res.stderr,
            timedOut = res.outcome == RootOutcome.TIMED_OUT,
            cancelled = res.outcome == RootOutcome.CANCELLED,
            truncated = res.outputTruncated,
            error = error,
        )
    }

    private suspend fun execShizuku(request: TerminalExecRequest, workDir: File): TerminalExecResult {
        val executor = shizukuExecutor
            ?: return terminalExecResult(
                mode = TerminalMode.SHIZUKU,
                exitCode = null,
                error = "Shizuku executor is unavailable",
            )
        val wrappedCommand = buildString {
            request.environment.forEach { (k, v) ->
                if (ENV_KEY_PATTERN.matches(k)) {
                    append(k).append('=').append(shellSingleQuote(v)).append(' ')
                }
            }
            append(request.command)
        }
        return executor.execute(wrappedCommand, workDir.absolutePath, request.timeoutMs)
    }

    override suspend fun startSession(request: TerminalExecRequest, label: String?): TerminalSessionInfo =
        withContext(Dispatchers.IO) {
            if (mutableRecoverySuspended.value) {
                throw IllegalStateException("Background terminal sessions are suspended in crash recovery mode")
            }
            require(request.mode == TerminalMode.SHELL || request.mode == TerminalMode.LINUX) {
                "Background sessions support SHELL or LINUX mode (got ${request.mode})"
            }
            if (request.mode == TerminalMode.LINUX && !linuxManager.refresh().installed) {
                throw IllegalStateException("On-demand Linux environment is not installed")
            }
            val runningCount = sessions.values.count { it.process.isAlive }
            if (runningCount >= TERMINAL_MAX_BG_SESSIONS) {
                throw IllegalStateException("Too many active background terminal sessions (limit $TERMINAL_MAX_BG_SESSIONS)")
            }
            val workDir = resolveWorkingDirectory(request.workingDirectory)
            val env = LinkedHashMap<String, String>().apply {
                if (request.mode == TerminalMode.LINUX) {
                    putAll(linuxManager.buildEnvironmentOverrides(System.getenv("PATH")))
                }
                putAll(request.environment)
            }
            val process = localBackend.start(
                TerminalStartSpec(
                    command = request.command,
                    mode = request.mode,
                    workingDirectory = workDir,
                    environment = env,
                    interactive = true,
                ),
            )
            val id = "term-" + UUID.randomUUID().toString().take(8)
            val session = ManagedBackgroundSession(
                sessionId = id,
                label = label?.trim()?.takeIf { it.isNotEmpty() },
                mode = request.mode,
                workingDirectory = workDir.absolutePath,
                startedAtMillis = System.currentTimeMillis(),
                process = process,
            )
            sessions[id] = session
            refreshActiveCount()
            session.toInfo()
        }

    override suspend fun listSessions(): List<TerminalSessionInfo> {
        refreshActiveCount()
        return sessions.values
            .sortedByDescending { it.startedAtMillis }
            .map { it.toInfo() }
    }

    override suspend fun readSessionOutput(sessionId: String, offset: Long, maxChars: Int): TerminalOutputChunk {
        val session = sessions[sessionId] ?: throw IllegalArgumentException("Unknown terminal session: $sessionId")
        val full = session.process.readCombinedOutput()
        val safeOffset = offset.coerceIn(0L, full.length.toLong()).toInt()
        val safeMax = maxChars.coerceIn(1, 256_000)
        val end = minOf(full.length, safeOffset + safeMax)
        val slice = full.substring(safeOffset, end)
        refreshActiveCount()
        return terminalOutputChunk(
            sessionId = sessionId,
            output = slice,
            nextOffset = end.toLong(),
            running = session.process.isAlive,
            exitCode = session.process.exitCode,
            truncated = session.process.outputTruncated || end < full.length,
        )
    }

    override suspend fun writeSessionInput(sessionId: String, input: String, appendNewline: Boolean) =
        withContext(Dispatchers.IO) {
            val session = sessions[sessionId] ?: throw IllegalArgumentException("Unknown terminal session: $sessionId")
            if (!session.process.isAlive) {
                throw IllegalStateException("Terminal session $sessionId is no longer running")
            }
            val payload = if (appendNewline) "$input\n" else input
            session.process.writeStdin(payload.toByteArray(Charsets.UTF_8))
        }

    override suspend fun stopSession(sessionId: String): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        val session = sessions.remove(sessionId) ?: return@withContext false
        session.process.requestStop()
        val deadline = nowNanos() + 2_000_000_000L
        while (session.process.isAlive && nowNanos() < deadline) {
            delay(15)
        }
        session.process.close()
        refreshActiveCount()
        true
    }

    override suspend fun stopAllSessions(): Int = withContext(NonCancellable + Dispatchers.IO) {
        stopAllSessionsBlocking()
    }

    private fun stopAllSessionsBlocking(): Int {
        val snapshot = sessions.keys.toList()
        var count = 0
        snapshot.forEach { id ->
            val session = sessions.remove(id) ?: return@forEach
            count++
            runCatching { session.process.close() }
        }
        refreshActiveCount()
        return count
    }

    override suspend fun linuxEnvironment(): LinuxEnvironmentInfo = linuxManager.refresh().toSdkInfo()

    private fun resolveWorkingDirectory(requested: String?): File {
        val base = defaultWorkingDirProvider().also { if (!it.exists()) runCatching { it.mkdirs() } }
        val clean = requested?.trim()?.takeIf { it.isNotEmpty() } ?: return base
        val candidate = File(clean)
        return if (candidate.isAbsolute) candidate else File(base, clean)
    }

    private fun refreshActiveCount() {
        mutableActiveCount.value = sessions.values.count { it.process.isAlive }
    }

    private companion object {
        val ENV_KEY_PATTERN = Regex("[A-Za-z_][A-Za-z0-9_]*")
    }
}
