package io.github.bytejuno.thetacore.terminal

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import io.github.bytejuno.thetacore.root.RootBridge
import io.github.bytejuno.thetacore.root.RootOutcome
import io.github.bytejuno.thetacore.root.rootSupervisorScript
import io.github.bytejuno.thetacore.root.rootProcessEnvironment
import io.github.bytejuno.thetacore.screen.virtualdisplay.ShizukuAccess
import io.github.bytejuno.thetacore.sdk.LinuxEnvironmentInfo
import io.github.bytejuno.thetacore.sdk.TerminalBridge
import io.github.bytejuno.thetacore.sdk.TerminalExecRequest
import io.github.bytejuno.thetacore.workspace.requireProjectDirectory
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
import java.util.concurrent.CopyOnWriteArrayList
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

internal const val TERMINAL_OUTPUT_BUFFER_BYTES = 512 * 1024
internal const val CONSOLE_SHELL_COMMAND = "pwd; exec sh -i"
internal const val TERMINAL_MAX_BG_SESSIONS = 16
internal const val TERMINAL_EXIT_TAIL_CHARS = 4_000
private const val TERMINAL_COMPLETED_EXIT_LIMIT = 64

/** Host-internal completion event emitted when a background terminal session exits. */
internal data class TerminalSessionExitEvent(
    val sessionId: String,
    val label: String?,
    val mode: TerminalMode,
    val workingDirectory: String,
    val exitCode: Int?,
    val durationMs: Long,
    val outputTail: String,
    val outputTruncated: Boolean,
    val stoppedExplicitly: Boolean,
)

internal data class TerminalStartSpec(
    val command: String,
    val mode: TerminalMode,
    val workingDirectory: File,
    val environment: Map<String, String>,
    val interactive: Boolean,
    val privileged: Boolean = false,
    val requireExistingDirectory: Boolean = false,
)

/** Managed process handle whose process group is guaranteed to be cleaned up on [requestStop]. */
internal interface ManagedTerminalProcess : AutoCloseable {
    val pty: PtySession? get() = null
    val isAlive: Boolean
    val exitCode: Int?
    val outputTruncated: Boolean
    fun readStdout(): String
    fun readStderr(): String
    fun readCombinedOutput(): String
    fun consoleTail(): ConsoleTail = ConsoleTail(readCombinedOutput(), outputTruncated)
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
        exec 2>/dev/null
        while [ ! -e "${'$'}d/done" ]; do sleep 0.05; done
    """.trimIndent()
    return """
        d=$dir
        [ -d "${'$'}d" ] || exit 125
        exec 3<&0
        if command -v setsid >/dev/null 2>&1; then
            setsid ${shellSingleQuote(shellPath)} -c ${shellSingleQuote(child)} theta-term ${shellSingleQuote(command)} ${if (interactive) "<&3" else "</dev/null"} &
        else
            printf 'setsid is required for safe terminal process cleanup\n' >&2
            exit 125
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
        # The launcher inherited the original stderr. Silence only supervisor job notifications.
        exec 2>/dev/null
        printf done > "${'$'}d/done"
        case "${'$'}group" in ''|*[!0-9]*) ;; *)
            kill -TERM -- -"${'$'}group" 2>/dev/null || kill -TERM "${'$'}group" 2>/dev/null
            sleep 0.05
            kill -KILL -- -"${'$'}group" 2>/dev/null || kill -KILL "${'$'}group" 2>/dev/null
            while kill -0 -- -"${'$'}group" 2>/dev/null; do
                sleep 0.02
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

internal data class ConsoleTail(val text: String, val clipped: Boolean)

internal class CombinedOutputBuffer(
    private val maxBytes: Int = TERMINAL_OUTPUT_BUFFER_BYTES,
    private val tailBytes: Int = minOf(maxBytes, 64 * 1024),
) {
    private val bytes = ByteArrayOutputStream()
    // Keep the original prefix for offset-based readers. Only long sessions need a second buffer.
    private var ring: ByteArray? = null
    private var cursor = 0
    private var cachedTail: ConsoleTail? = null
    init { require(tailBytes in 1..maxBytes) }
    @Volatile var truncated: Boolean = false
        private set

    fun append(chunk: ByteArray, length: Int) {
        synchronized(bytes) {
            cachedTail = null
            if (ring != null || bytes.size() + length > tailBytes) {
                val buffer = ring ?: ByteArray(tailBytes).also {
                    bytes.toByteArray().copyInto(it)
                    cursor = bytes.size() % tailBytes
                    ring = it
                }
                val count = minOf(length, tailBytes)
                val first = minOf(count, tailBytes - cursor)
                chunk.copyInto(buffer, cursor, length - count, length - count + first)
                chunk.copyInto(buffer, 0, length - count + first, length)
                cursor = (cursor + count) % tailBytes
            }
            val keep = minOf(length, (maxBytes - bytes.size()).coerceAtLeast(0))
            if (keep > 0) bytes.write(chunk, 0, keep)
            if (keep < length) truncated = true
        }
    }

    fun text(): String = synchronized(bytes) { bytes.toString(Charsets.UTF_8.name()) }

    fun tail(): ConsoleTail = synchronized(bytes) {
        cachedTail ?: run {
            val buffer = ring
            if (buffer == null) ConsoleTail(text(), false) else {
                val ordered = ByteArray(tailBytes)
                buffer.copyInto(ordered, 0, cursor)
                buffer.copyInto(ordered, tailBytes - cursor, 0, cursor)
                // A rolling window may start part way through a UTF-8 character.
                var start = 0
                while (start < ordered.size && ordered[start].toInt() and 0xc0 == 0x80) start++
                ConsoleTail(String(ordered, start, ordered.size - start, Charsets.UTF_8), true)
            }
        }.also { cachedTail = it }
    }
}

/**
 * Default process-group managed local shell backend.
 * Uses POSIX `setsid` process-group supervision on Android/Linux, and falls back to `cmd.exe /c` on Windows JVMs.
 */
internal class PosixProcessGroupBackend(
    private val scratchDir: File,
) : LocalShellBackend {

    override fun start(spec: TerminalStartSpec): ManagedTerminalProcess {
        if (spec.requireExistingDirectory) requireProjectDirectory(spec.workingDirectory)
        else if (!spec.workingDirectory.exists()) spec.workingDirectory.mkdirs()
        val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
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
        val script = if (spec.privileged) rootSupervisorScript(spec.command, receiptDir, spec.interactive) else buildPosixSupervisorScript(
            command = spec.command,
            receiptDir = receiptDir,
            workingDirectory = spec.workingDirectory.absolutePath,
            interactive = spec.interactive,
            shellPath = shellPath,
        )
        val builder = if (spec.privileged) ProcessBuilder("su", "-c", script) else ProcessBuilder(shellPath, "-c", script)
        builder.directory(spec.workingDirectory)
        if (spec.privileged) {
            builder.environment().clear()
            builder.environment().putAll(rootProcessEnvironment())
        } else {
            builder.environment().putAll(spec.environment)
        }
        val process = try {
            builder.start()
        } catch (error: IOException) {
            receiptDir.deleteRecursively()
            throw error
        }
        return PosixManagedProcess(process, receiptDir, spec.privileged)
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
    private val privileged: Boolean = false,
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

    @Volatile private var closedAfterExit = false

    override val isAlive: Boolean
        get() = !closedAfterExit && (process.isAlive || stdout.reader.isAlive || stderr.reader.isAlive ||
            (privileged && !supervisorCleaned && readReceipt("not-started") != "not-started"))

    override val exitCode: Int?
        get() = completedExitCode ?: readReceipt("code")?.toIntOrNull()
            ?: if (!process.isAlive) runCatching { process.exitValue() }.getOrNull() else null

    @Volatile private var completedExitCode: Int? = null

    override val outputTruncated: Boolean
        get() = stdout.truncated || stderr.truncated || combined.truncated

    override fun readStdout(): String = stdout.text()
    override fun readStderr(): String = stderr.text()
    override fun readCombinedOutput(): String = combined.text()
    override fun consoleTail(): ConsoleTail = combined.tail()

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
            // Do not kill the supervisor before it confirms descendant cleanup. In particular,
            // terminating a su client cannot terminate daemon-owned privileged children.
        }
    }

    override fun close() {
        requestStop()
        runCatching { stdin.close() }
        if (!isAlive) {
            completedExitCode = exitCode
            closedAfterExit = true
            // Retain receipts until the privileged supervisor confirms the group has disappeared.
            listOf("group", "code", "stop", "done", "clean", "ready", "rejected", "launched", "not-started").forEach {
                runCatching { File(receiptDir, it).delete() }
            }
            runCatching { receiptDir.delete() }
        }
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
    override fun consoleTail(): ConsoleTail = combined.tail()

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
    val backend: TerminalBackend,
    val label: String?,
    val mode: TerminalMode,
    val workingDirectory: String,
    val startedAtMillis: Long,
    val process: ManagedTerminalProcess,
    val quickShell: Boolean,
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
    private val workspaceProvider: () -> File = defaultWorkingDirProvider,
    private val ptyBackend: LocalShellBackend? = null,
) : TerminalBridge {

    private val foreground = ConcurrentHashMap.newKeySet<ManagedTerminalProcess>()
    private val sessions = ConcurrentHashMap<String, ManagedBackgroundSession>()
    private val exitListeners = ConcurrentHashMap<String, CopyOnWriteArrayList<(TerminalSessionExitEvent) -> Unit>>()
    private val explicitStops = ConcurrentHashMap.newKeySet<String>()
    private val completedExitLock = Any()
    private val completedExitOrder = ArrayDeque<String>()
    private val completedExitEvents = ConcurrentHashMap<String, TerminalSessionExitEvent>()
    private val mutableRecoverySuspended = MutableStateFlow(false)
    val recoverySuspended: StateFlow<Boolean> = mutableRecoverySuspended.asStateFlow()

    private val mutableActiveCount = MutableStateFlow(0)
    val activeSessionCount: StateFlow<Int> = mutableActiveCount.asStateFlow()

    fun setRecoverySuspended(suspended: Boolean) {
        mutableRecoverySuspended.value = suspended
        linuxManager.setRecoverySuspended(suspended)
        if (suspended) {
            foreground.forEach { it.requestStop() }
            stopAllSessionsBlocking()
        }
    }

    override suspend fun exec(request: TerminalExecRequest): TerminalExecResult = try {
        exec(request, null)
    } catch (denied: TerminalAdmissionDenied) {
        terminalExecResult(mode = request.mode, exitCode = null, error = denied.message)
    }

    internal suspend fun exec(request: TerminalExecRequest, plan: TerminalToolPlan?): TerminalExecResult {
        currentCoroutineContext().ensureActive()
        checkExecutionAllowed()
        plan?.prepare(request.mode)
        checkExecutionAllowed()
        val workDir = resolveWorkingDirectory(request.workingDirectory)
        return when (request.mode) {
            TerminalMode.SHELL -> execLocal(request, workDir, extraEnv = emptyMap())
            TerminalMode.LINUX -> execLinux(request, workDir, plan)
            TerminalMode.ROOT -> execRoot(request, workDir)
            TerminalMode.SHIZUKU -> execShizuku(request, workDir)
        }
    }

    private fun checkExecutionAllowed() {
        if (mutableRecoverySuspended.value) throw TerminalAdmissionDenied("Terminal execution suspended during crash recovery")
    }

    private suspend fun linuxStartSpec(request: TerminalExecRequest, workDir: File, interactive: Boolean, plan: TerminalToolPlan?): TerminalStartSpec {
        check(!mutableRecoverySuspended.value) { "Linux environment is suspended in crash recovery mode" }
        val mode = linuxManager.refresh().runtimeMode
        check(linuxManager.state.value.installed) { "On-demand Linux environment is not installed. Install it from Settings -> Host Capabilities first." }
        val workspace = workspaceProvider().canonicalFile.also { it.mkdirs() }
        val requestedPath = workDir.canonicalFile.toPath()
        val workspacePath = workspace.toPath()
        val mounts = (request as? ManualTerminalRequest)?.mounts.orEmpty()
        if (request is ManualTerminalRequest) {
            if (request.workingDirectory != null) requireProjectDirectory(workDir)
            mounts.forEach { requireProjectDirectory(it.directory) }
        }
        val shared = sharedLinuxDirectory(requestedPath.toFile(), mounts)
        val containerDir = shared ?: if (requestedPath.startsWith(workspacePath)) {
            val relative = workspacePath.relativize(requestedPath).toString().replace(File.separatorChar, '/')
            if (relative.isEmpty()) "/workspace" else "/workspace/$relative"
        } else {
            require(request !is ProjectTerminalRequest && request !is ManualTerminalRequest) {
                "Linux cannot access this project folder. Choose a folder inside the shared workspace or use the local shell."
            }
            "/workspace"
        }
        val terminalEnv = if (request is ManualTerminalRequest) mapOf("COLORTERM" to "truecolor", "HISTFILE" to "/dev/null") else emptyMap()
        val environment = linuxManager.buildEnvironmentOverrides() + terminalEnv + request.environment
        require(environment.keys.all { ENV_KEY_PATTERN.matches(it) }) { "Invalid Linux environment variable name" }
        val envArgs = environment.map { (key, value) -> shellSingleQuote("$key=$value") }.joinToString(" ")
        val rootfs = linuxManager.rootfsDirectory
        val shell = when {
            java.nio.file.Files.exists(File(rootfs, "bin/sh").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) -> "/bin/sh"
            java.nio.file.Files.exists(File(rootfs, "bin/ash").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) -> "/bin/ash"
            else -> "/usr/bin/env sh"
        }
        val commandLine = if (request is ManualTerminalRequest && request.command == CONSOLE_SHELL_COMMAND) {
            "pwd; if [ -x /bin/bash ]; then exec /bin/bash -i; else exec sh -i; fi"
        } else request.command
        val inner = "cd ${shellSingleQuote(containerDir)} || exit 126\n$commandLine"
        if (mode != LinuxRuntimeMode.NO_ROOT_PROOT) plan?.approveLinuxRoot(mode)
        currentCoroutineContext().ensureActive()
        checkExecutionAllowed()
        val root = if (mode == LinuxRuntimeMode.NO_ROOT_PROOT) null else try {
            rootBridgeProvider()?.execute("id -u", 10_000)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (mode == LinuxRuntimeMode.AUTO) throw error
            null
        }
        val rootAvailable = root?.outcome == RootOutcome.COMPLETED && root.exitCode == 0 && root.stdout.trim() == "0"
        if (rootAvailable) {
            val launch = "exec chroot ${shellSingleQuote(rootfs.absolutePath)} /usr/bin/env -i $envArgs $shell -c ${shellSingleQuote(inner)}"
            val command = if (mounts.isEmpty()) buildLinuxMountScript(rootfs, workspace) + "\n" + launch
                else privateLinuxLaunch(rootfs, workspace, mounts, launch)
            return TerminalStartSpec(command, TerminalMode.LINUX, workspace, emptyMap(), interactive, privileged = true)
        }
        check(mode != LinuxRuntimeMode.ROOT_CHROOT) {
            "Root chroot mode is selected, but Root access (uid=0) is unavailable. Grant Root permission or switch to Non-Root (proot) mode in Settings."
        }
        val proot = linuxManager.findProotBinary() ?: throw IllegalStateException(
            if (mode == LinuxRuntimeMode.NO_ROOT_PROOT) {
                "Non-Root (proot) mode is selected, but no executable proot binary is configured. Configure a host proot path or install proot on demand in Settings (Android 10+ W^X may require an executable external binary path)."
            } else "Linux rootfs requires Root permission for a native chroot container, or an external proot runtime. " +
                "Grant Root or installProot(url, expectedSha256) / configure THETA_PROOT_PATH. " +
                "Android 10+ W^X may prohibit executing downloaded binaries in app data; use an executable external proot path or Root.",
        )
        val binds = mounts.joinToString("") { "-b ${shellSingleQuote(it.path + ":" + it.target + "!")} " }
        val command = "exec ${shellSingleQuote(proot.absolutePath)} -r ${shellSingleQuote(rootfs.absolutePath)} -0 " +
            "-w ${shellSingleQuote(containerDir)} -b /dev -b /proc -b /sys " +
            "-b ${shellSingleQuote(workspace.absolutePath + ":/workspace")} ${binds}/usr/bin/env -i $envArgs $shell -c ${shellSingleQuote(inner)}"
        return TerminalStartSpec(command, TerminalMode.LINUX, workspace, mapOf(
            "PROOT_TMP_DIR" to linuxManager.prootTemporaryDirectory().absolutePath, "PROOT_NO_SECCOMP" to "1",
        ), interactive)
    }

    private suspend fun execLinux(request: TerminalExecRequest, workDir: File, plan: TerminalToolPlan?): TerminalExecResult {
        var lease: AutoCloseable? = null
        try {
            lease = linuxManager.acquireContainer()
            val spec = linuxStartSpec(request, workDir, false, plan)
            plan?.select(spec.backend)
            return execLocal(request, workDir, emptyMap(), spec)
        } catch (denied: TerminalAdmissionDenied) {
            throw denied
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return terminalExecResult(mode = TerminalMode.LINUX, exitCode = null, error = error.message ?: error.javaClass.simpleName)
        } finally { lease?.close() }
    }

    private suspend fun execLocal(
        request: TerminalExecRequest,
        workDir: File,
        extraEnv: Map<String, String>,
        startSpec: TerminalStartSpec? = null,
    ): TerminalExecResult = withContext(Dispatchers.IO) {
        val mergedEnv = LinkedHashMap<String, String>(extraEnv).apply { putAll(request.environment) }
        checkExecutionAllowed()
        val process = try {
            localBackend.start(
                startSpec ?: TerminalStartSpec(
                    command = request.command,
                    mode = request.mode,
                    workingDirectory = workDir,
                    environment = mergedEnv,
                    interactive = false,
                    requireExistingDirectory = request is ManualTerminalRequest && request.workingDirectory != null,
                ),
            )
        } catch (error: Exception) {
            return@withContext terminalExecResult(
                mode = request.mode,
                exitCode = null,
                error = error.message ?: error.javaClass.simpleName,
            )
        }
        foreground.add(process)
        if (mutableRecoverySuspended.value) process.requestStop()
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
                    while (process.isAlive) {
                        delay(15)
                    }
                }
                process.close()
                foreground.remove(process)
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

    private val quickShellLock = Mutex()

    // Only resume shells created by this shortcut, never a tool process with a matching label.
    internal suspend fun openQuickShell(request: ManualTerminalRequest, label: String): TerminalSessionInfo =
        quickShellLock.withLock {
            checkExecutionAllowed()
            require(request.mode == TerminalMode.SHELL)
            val path = resolveWorkingDirectory(request.workingDirectory).absolutePath
            sessions.values.firstOrNull { it.quickShell && it.workingDirectory == path && it.process.isAlive }
                ?.toInfo() ?: startSession(request, label, null, quickShell = true)
        }

    override suspend fun startSession(request: TerminalExecRequest, label: String?): TerminalSessionInfo =
        startSession(request, label, null)

    internal suspend fun startSession(request: TerminalExecRequest, label: String?, plan: TerminalToolPlan?,
        quickShell: Boolean = false): TerminalSessionInfo =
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
            val lease = if (request.mode == TerminalMode.LINUX) linuxManager.acquireContainer() else null
            val spec: TerminalStartSpec
            val process = try {
                spec = if (request.mode == TerminalMode.LINUX) linuxStartSpec(request, workDir, true, plan) else
                    TerminalStartSpec(request.command, request.mode, workDir, request.environment, true,
                        requireExistingDirectory = request is ManualTerminalRequest && request.workingDirectory != null)
                plan?.select(spec.backend)
                currentCoroutineContext().ensureActive()
                checkExecutionAllowed()
                val backend = if (request is ManualTerminalRequest) ptyBackend ?: localBackend else localBackend
                val managed = backend.start(spec)
                if (lease == null) managed else object : ManagedTerminalProcess by managed {
                    override fun close() {
                        managed.close()
                        if (!managed.isAlive) lease.close()
                    }
                }
            } catch (error: Exception) { lease?.close(); throw error }
            val id = "term-" + UUID.randomUUID().toString().take(8)
            val session = ManagedBackgroundSession(
                sessionId = id,
                backend = spec.backend,
                label = label?.trim()?.takeIf { it.isNotEmpty() },
                mode = request.mode,
                workingDirectory = workDir.absolutePath,
                startedAtMillis = System.currentTimeMillis(),
                process = process,
                quickShell = quickShell,
            )
            sessions[id] = session
            // Reap completed sessions without waiting for the user to press Stop.
            thread(name = "theta-container-reap", isDaemon = true) {
                while (process.isAlive) Thread.sleep(20)
                process.close()
                if (process.pty != null) {
                    explicitStops.remove(id)
                    refreshActiveCount()
                    return@thread
                }
                val tail = runCatching { process.consoleTail() }.getOrDefault(ConsoleTail("", false))
                val event = TerminalSessionExitEvent(
                    sessionId = id,
                    label = session.label,
                    mode = session.mode,
                    workingDirectory = session.workingDirectory,
                    exitCode = process.exitCode,
                    durationMs = (System.currentTimeMillis() - session.startedAtMillis).coerceAtLeast(0L),
                    outputTail = tail.text.takeLast(TERMINAL_EXIT_TAIL_CHARS),
                    outputTruncated = tail.clipped || process.outputTruncated || tail.text.length > TERMINAL_EXIT_TAIL_CHARS,
                    stoppedExplicitly = explicitStops.remove(id),
                )
                recordCompletedExit(event)
                refreshActiveCount()
                exitListeners.remove(id)?.forEach { listener ->
                    runCatching { listener(event) }
                }
            }
            if (mutableRecoverySuspended.value) {
                if (process.pty == null) explicitStops.add(id)
                sessions.remove(id, session)
                process.requestStop()
                throw TerminalAdmissionDenied("Terminal execution suspended during crash recovery")
            }
            refreshActiveCount()
            session.toInfo()
        }

    internal fun observeSessionExit(sessionId: String, listener: (TerminalSessionExitEvent) -> Unit) {
        completedExitEvents[sessionId]?.let { already ->
            runCatching { listener(already) }
            return
        }
        val bucket = exitListeners.computeIfAbsent(sessionId) { CopyOnWriteArrayList() }
        bucket.add(listener)
        // Re-check after registering to close the race with the reap thread finishing.
        completedExitEvents[sessionId]?.let { already ->
            if (bucket.remove(listener)) {
                runCatching { listener(already) }
            }
        }
    }

    internal fun unobserveSessionExit(sessionId: String) {
        exitListeners.remove(sessionId)
    }

    internal fun isSessionRunning(sessionId: String): Boolean =
        sessions[sessionId]?.process?.let { it.pty == null && it.isAlive } == true

    internal fun readSessionTail(sessionId: String, maxChars: Int = TERMINAL_EXIT_TAIL_CHARS): String? {
        val safeMax = maxChars.coerceIn(1, 65_536)
        val session = sessions[sessionId]
        if (session?.process?.pty != null) return null
        if (session != null) {
            return runCatching { session.process.consoleTail().text.takeLast(safeMax) }.getOrNull()
        }
        return completedExitEvents[sessionId]?.outputTail?.takeLast(safeMax)
    }

    private fun recordCompletedExit(event: TerminalSessionExitEvent) {
        synchronized(completedExitLock) {
            completedExitOrder.remove(event.sessionId)
            completedExitOrder.addLast(event.sessionId)
            completedExitEvents[event.sessionId] = event
            while (completedExitOrder.size > TERMINAL_COMPLETED_EXIT_LIMIT) {
                val oldest = completedExitOrder.removeFirst()
                completedExitEvents.remove(oldest)
            }
        }
    }

    // Private interactive sessions belong to the UI. Never route plugin or tool reads,
    // writes, watch notifications or stop requests to a user's foreground program.
    internal fun consolePty(id: String): PtySession? = sessions[id]?.process?.pty

    override suspend fun listSessions(): List<TerminalSessionInfo> = consoleSessions(includePrivate = false)

    internal fun consoleSessions(includePrivate: Boolean = true): List<TerminalSessionInfo> {
        refreshActiveCount()
        return sessions.values
            .filter { includePrivate || it.process.pty == null }
            .sortedByDescending { it.startedAtMillis }
            .map { it.toInfo() }
    }

    internal fun readConsoleTail(id: String): ConsoleTail? = sessions[id]?.process?.consoleTail()

    override suspend fun readSessionOutput(sessionId: String, offset: Long, maxChars: Int): TerminalOutputChunk {
        val session = sessions[sessionId]?.takeIf { it.process.pty == null }
            ?: throw IllegalArgumentException("Unknown terminal session: $sessionId")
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

    internal fun sessionBackend(id: String): TerminalBackend? = sessions[id]?.takeIf { it.process.pty == null }?.backend

    override suspend fun writeSessionInput(sessionId: String, input: String, appendNewline: Boolean) =
        writeSessionInput(sessionId, input, appendNewline, null)

    internal suspend fun writeSessionInput(sessionId: String, input: String, appendNewline: Boolean, plan: TerminalToolPlan?) =
        withContext(Dispatchers.IO) {
            val session = sessions[sessionId]?.takeIf { it.process.pty == null }
                ?: throw IllegalArgumentException("Unknown terminal session: $sessionId")
            checkExecutionAllowed()
            plan?.prepareWrite(session.backend)
            currentCoroutineContext().ensureActive()
            checkExecutionAllowed()
            if (sessions[sessionId] !== session || !session.process.isAlive) {
                throw IllegalStateException("Terminal session $sessionId is no longer running")
            }
            val payload = if (appendNewline) "$input\n" else input
            session.process.writeStdin(payload.toByteArray(Charsets.UTF_8))
        }

    override suspend fun stopSession(sessionId: String): Boolean = stopConsoleSession(sessionId, includePrivate = false)

    internal suspend fun stopConsoleSession(sessionId: String, includePrivate: Boolean = true): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        val session = sessions[sessionId] ?: return@withContext false
        if ((!includePrivate && session.process.pty != null) || !sessions.remove(sessionId, session)) return@withContext false
        if (session.process.isAlive && session.process.pty == null) explicitStops.add(sessionId)
        session.process.requestStop()
        while (session.process.isAlive) {
            delay(15)
        }
        session.process.close()
        refreshActiveCount()
        true
    }

    override suspend fun stopAllSessions(): Int = stopAllConsoleSessions(includePrivate = false)

    internal suspend fun stopAllConsoleSessions(includePrivate: Boolean = true): Int = withContext(NonCancellable + Dispatchers.IO) {
        val snapshot = sessions.values.filter { includePrivate || it.process.pty == null }.map { it.sessionId }
        snapshot.forEach {
            if (sessions[it]?.process?.isAlive == true && consolePty(it) == null) explicitStops.add(it)
            sessions[it]?.process?.requestStop()
        }
        snapshot.count { stopConsoleSession(it, includePrivate) }
    }

    private fun stopAllSessionsBlocking(): Int {
        val snapshot = sessions.keys.toList()
        var count = 0
        snapshot.forEach { id ->
            val session = sessions.remove(id) ?: return@forEach
            if (session.process.pty == null && session.process.isAlive) explicitStops.add(id)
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

/** Only project launches require an exact Linux mapping. Keep the regular bridge defaults for other requests. */
internal fun TerminalExecRequest.inProject(directory: File?): TerminalExecRequest =
    if (directory == null) this else ProjectTerminalRequest(this, requireProjectDirectory(directory))

private class ProjectTerminalRequest(request: TerminalExecRequest, directory: File) : TerminalExecRequest by request {
    override val workingDirectory = request.workingDirectory?.trim()?.takeIf { it.isNotEmpty() }?.let {
        val target = File(it)
        if (target.isAbsolute) target.path else File(directory, it).path
    } ?: directory.path
}
