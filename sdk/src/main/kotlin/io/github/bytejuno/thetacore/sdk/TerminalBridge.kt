package io.github.bytejuno.thetacore.sdk

import java.util.Collections

/** Execution backend mode for [TerminalBridge] commands and background sessions (API Level 2). */
enum class TerminalMode {
    SHELL,
    LINUX,
    ROOT,
    SHIZUKU,
}

/** Command execution specification constructed via [terminalExecRequest]. */
interface TerminalExecRequest {
    val command: String
    val mode: TerminalMode
    val workingDirectory: String?
    val environment: Map<String, String>
    val timeoutMs: Long
}

class TerminalExecBuilder(val command: String) {
    var mode: TerminalMode = TerminalMode.SHELL
    var workingDirectory: String? = null
    var environment: Map<String, String> = emptyMap()
    var timeoutMs: Long = 30_000L

    fun build(): TerminalExecRequest {
        require(command.isNotBlank()) { "Terminal command must not be blank" }
        require('\u0000' !in command) { "Terminal command must not contain NUL bytes" }
        require(timeoutMs in 100L..600_000L) { "Terminal timeoutMs must be within 100..600000" }
        return TerminalExecRequestImpl(
            command = command,
            mode = mode,
            workingDirectory = workingDirectory?.trim()?.takeIf { it.isNotEmpty() },
            environment = Collections.unmodifiableMap(LinkedHashMap(environment)),
            timeoutMs = timeoutMs,
        )
    }
}

fun terminalExecRequest(
    command: String,
    configure: TerminalExecBuilder.() -> Unit = {},
): TerminalExecRequest = TerminalExecBuilder(command).apply(configure).build()

/** Result of a foreground command executed through [TerminalBridge.exec]. */
interface TerminalExecResult {
    val mode: TerminalMode
    val exitCode: Int?
    val stdout: String
    val stderr: String
    val timedOut: Boolean
    val cancelled: Boolean
    val truncated: Boolean
    val error: String?
    val isSuccess: Boolean get() = exitCode == 0 && !timedOut && !cancelled && error == null
}

fun terminalExecResult(
    mode: TerminalMode,
    exitCode: Int?,
    stdout: String = "",
    stderr: String = "",
    timedOut: Boolean = false,
    cancelled: Boolean = false,
    truncated: Boolean = false,
    error: String? = null,
): TerminalExecResult = TerminalExecResultImpl(
    mode = mode,
    exitCode = exitCode,
    stdout = stdout,
    stderr = stderr,
    timedOut = timedOut,
    cancelled = cancelled,
    truncated = truncated,
    error = error,
)

/** Metadata snapshot of a managed persistent background terminal session. */
interface TerminalSessionInfo {
    val sessionId: String
    val label: String?
    val mode: TerminalMode
    val workingDirectory: String
    val running: Boolean
    val exitCode: Int?
    val startedAtMillis: Long
}

fun terminalSessionInfo(
    sessionId: String,
    label: String? = null,
    mode: TerminalMode = TerminalMode.SHELL,
    workingDirectory: String = "",
    running: Boolean = true,
    exitCode: Int? = null,
    startedAtMillis: Long = 0L,
): TerminalSessionInfo = TerminalSessionInfoImpl(
    sessionId = sessionId,
    label = label,
    mode = mode,
    workingDirectory = workingDirectory,
    running = running,
    exitCode = exitCode,
    startedAtMillis = startedAtMillis,
)

/** Incremental output chunk read from a background terminal session. */
interface TerminalOutputChunk {
    val sessionId: String
    val output: String
    val nextOffset: Long
    val running: Boolean
    val exitCode: Int?
    val truncated: Boolean
}

fun terminalOutputChunk(
    sessionId: String,
    output: String,
    nextOffset: Long,
    running: Boolean,
    exitCode: Int? = null,
    truncated: Boolean = false,
): TerminalOutputChunk = TerminalOutputChunkImpl(
    sessionId = sessionId,
    output = output,
    nextOffset = nextOffset,
    running = running,
    exitCode = exitCode,
    truncated = truncated,
)

/** Status snapshot of the host's on-demand local Linux environment. */
interface LinuxEnvironmentInfo {
    val installed: Boolean
    val profile: String?
    val rootfsPath: String?
    val availableTools: Set<String>
    val recoverySuspended: Boolean
}

fun linuxEnvironmentInfo(
    installed: Boolean,
    profile: String? = null,
    rootfsPath: String? = null,
    availableTools: Set<String> = emptySet(),
    recoverySuspended: Boolean = false,
): LinuxEnvironmentInfo = LinuxEnvironmentInfoImpl(
    installed = installed,
    profile = profile,
    rootfsPath = rootfsPath,
    availableTools = Collections.unmodifiableSet(LinkedHashSet(availableTools)),
    recoverySuspended = recoverySuspended,
)

/**
 * Host direct bridge on [PluginContext] for local Shell / Linux environment, Root,
 * and Shizuku command execution and process-group managed background sessions (API Level 2).
 */
interface TerminalBridge {
    suspend fun exec(request: TerminalExecRequest): TerminalExecResult

    suspend fun exec(
        command: String,
        mode: TerminalMode = TerminalMode.SHELL,
        workingDirectory: String? = null,
        environment: Map<String, String> = emptyMap(),
        timeoutMs: Long = 30_000L,
    ): TerminalExecResult = exec(
        terminalExecRequest(command) {
            this.mode = mode
            this.workingDirectory = workingDirectory
            this.environment = environment
            this.timeoutMs = timeoutMs
        },
    )

    suspend fun startSession(request: TerminalExecRequest, label: String? = null): TerminalSessionInfo
    suspend fun listSessions(): List<TerminalSessionInfo>
    suspend fun readSessionOutput(sessionId: String, offset: Long = 0L, maxChars: Int = 65_536): TerminalOutputChunk
    suspend fun writeSessionInput(sessionId: String, input: String, appendNewline: Boolean = false)
    suspend fun stopSession(sessionId: String): Boolean
    suspend fun stopAllSessions(): Int
    suspend fun linuxEnvironment(): LinuxEnvironmentInfo
}

internal object UnsupportedTerminalBridge : TerminalBridge {
    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("TerminalBridge is not available in this PluginContext")

    override suspend fun exec(request: TerminalExecRequest): TerminalExecResult = unsupported()
    override suspend fun startSession(request: TerminalExecRequest, label: String?): TerminalSessionInfo = unsupported()
    override suspend fun listSessions(): List<TerminalSessionInfo> = unsupported()
    override suspend fun readSessionOutput(sessionId: String, offset: Long, maxChars: Int): TerminalOutputChunk = unsupported()
    override suspend fun writeSessionInput(sessionId: String, input: String, appendNewline: Boolean) = unsupported()
    override suspend fun stopSession(sessionId: String): Boolean = unsupported()
    override suspend fun stopAllSessions(): Int = unsupported()
    override suspend fun linuxEnvironment(): LinuxEnvironmentInfo = unsupported()
}

private class TerminalExecRequestImpl(
    override val command: String,
    override val mode: TerminalMode,
    override val workingDirectory: String?,
    override val environment: Map<String, String>,
    override val timeoutMs: Long,
) : TerminalExecRequest

private class TerminalExecResultImpl(
    override val mode: TerminalMode,
    override val exitCode: Int?,
    override val stdout: String,
    override val stderr: String,
    override val timedOut: Boolean,
    override val cancelled: Boolean,
    override val truncated: Boolean,
    override val error: String?,
) : TerminalExecResult

private class TerminalSessionInfoImpl(
    override val sessionId: String,
    override val label: String?,
    override val mode: TerminalMode,
    override val workingDirectory: String,
    override val running: Boolean,
    override val exitCode: Int?,
    override val startedAtMillis: Long,
) : TerminalSessionInfo

private class TerminalOutputChunkImpl(
    override val sessionId: String,
    override val output: String,
    override val nextOffset: Long,
    override val running: Boolean,
    override val exitCode: Int?,
    override val truncated: Boolean,
) : TerminalOutputChunk

private class LinuxEnvironmentInfoImpl(
    override val installed: Boolean,
    override val profile: String?,
    override val rootfsPath: String?,
    override val availableTools: Set<String>,
    override val recoverySuspended: Boolean,
) : LinuxEnvironmentInfo
