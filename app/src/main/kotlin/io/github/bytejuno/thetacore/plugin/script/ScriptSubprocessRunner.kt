package io.github.bytejuno.thetacore.plugin.script

import io.github.bytejuno.thetacore.sdk.TerminalBridge
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolSpec
import io.github.bytejuno.thetacore.sdk.terminalExecRequest
import io.github.bytejuno.thetacore.terminal.LinuxEnvironmentManager
import io.github.bytejuno.thetacore.terminal.shellSingleQuote
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Runs compilation-free script tools (`.sh`, `.py`, `.js`) via the host's [TerminalBridge],
 * passing structured JSON input and parsing either structured [ToolResult] JSON envelopes or plain text stdout.
 *
 * Tracks active jobs by namespace so disabling a script plugin or entering crash-recovery mode
 * cancels running invocations immediately and triggers process-group cleanup.
 */
internal class ScriptSubprocessRunner(
    private val terminalBridge: TerminalBridge,
    private val linuxManager: LinuxEnvironmentManager,
    private val workspaceDirProvider: () -> File,
    private val recoverySuspendedProvider: () -> Boolean,
) {
    private val activeJobs = ConcurrentHashMap<String, MutableSet<Job>>()

    fun cancelNamespace(namespace: String) {
        activeJobs.remove(namespace)?.toList()?.forEach { job ->
            runCatching { job.cancel(CancellationException("Script namespace '$namespace' disabled or removed")) }
        }
    }

    fun cancelAll() {
        activeJobs.keys.toList().forEach(::cancelNamespace)
    }

    fun createTool(namespace: String, scriptFile: File, metadata: ScriptToolMetadata): Tool =
        ScriptExecutableTool(namespace, scriptFile, metadata)

    private inner class ScriptExecutableTool(
        private val namespace: String,
        private val scriptFile: File,
        private val metadata: ScriptToolMetadata,
    ) : Tool {
        override val id: String = metadata.name
        override val spec: ToolSpec = ToolSpec(
            name = metadata.name,
            description = metadata.description,
            inputSchema = metadata.inputSchema,
            risk = metadata.risk,
            idempotent = false,
            parallelSafe = false,
            timeoutMs = metadata.timeoutMs,
        )

        override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
            currentCoroutineContext().ensureActive()
            if (recoverySuspendedProvider()) {
                return ToolResult(
                    text = "Script tools are disabled while crash recovery mode is active",
                    isError = true,
                    effect = ToolEffect.NONE,
                )
            }
            if (!scriptFile.isFile) {
                return ToolResult(
                    text = "Script file not found: ${scriptFile.absolutePath}",
                    isError = true,
                    effect = ToolEffect.NONE,
                )
            }
            val job = currentCoroutineContext()[Job]
            val bucket = activeJobs.computeIfAbsent(namespace) { java.util.Collections.synchronizedSet(mutableSetOf()) }
            if (job != null) bucket.add(job)
            try {
                val workspaceDir = workspaceDirProvider().also { if (!it.exists()) runCatching { it.mkdirs() } }
                val payloadJson = buildJsonObject {
                    put("args", args)
                    put("sessionId", env.sessionId)
                    put("runId", env.runId)
                    put("callId", env.callId)
                    put("workspaceDir", workspaceDir.absolutePath)
                }.toString()

                val interpreter = ScriptMetadataParser.resolveInterpreter(scriptFile, metadata.interpreter)
                val linuxInfo = linuxManager.info()
                val useLinux = linuxInfo.installed && !linuxInfo.recoverySuspended &&
                    (linuxManager.findToolBinary(File(interpreter).name) != null)
                val effectiveInterpreter = if (useLinux) File(interpreter).name else interpreter
                val mode = if (useLinux) TerminalMode.LINUX else TerminalMode.SHELL

                val envVars = linkedMapOf(
                    "THETA_TOOL_INPUT" to payloadJson,
                    "THETA_SESSION_ID" to env.sessionId,
                    "THETA_RUN_ID" to env.runId,
                    "THETA_CALL_ID" to env.callId,
                    "THETA_WORKSPACE_DIR" to workspaceDir.absolutePath,
                    "THETA_SCRIPT_DIR" to (scriptFile.parentFile?.absolutePath ?: workspaceDir.absolutePath),
                )

                val command = buildInvocationCommand(effectiveInterpreter, scriptFile, payloadJson)
                val execResult = terminalBridge.exec(
                    terminalExecRequest(command) {
                        this.mode = mode
                        this.workingDirectory = workspaceDir.absolutePath
                        this.environment = envVars
                        this.timeoutMs = metadata.timeoutMs
                    },
                )
                return parseScriptExecutionResult(execResult)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return ToolResult(
                    text = error.message ?: error.javaClass.simpleName,
                    isError = true,
                    effect = ToolEffect.UNKNOWN,
                )
            } finally {
                if (job != null) bucket.remove(job)
            }
        }
    }

    companion object {
        internal fun buildInvocationCommand(interpreter: String, scriptFile: File, payloadJson: String): String {
            val isWindows = System.getProperty("os.name", "").lowercase().contains("win")
            if (isWindows) {
                // On Windows JVM tests, pass THETA_TOOL_INPUT via environment and invoke interpreter directly.
                val quotedScript = "\"${scriptFile.absolutePath}\""
                return if (interpreter == "sh" || interpreter.endsWith("/sh")) {
                    // Prefer Git Bash / sh if available, otherwise fall back cleanly.
                    "sh $quotedScript"
                } else {
                    "$interpreter $quotedScript"
                }
            }
            val quotedInterp = shellSingleQuote(interpreter)
            val quotedScript = shellSingleQuote(scriptFile.absolutePath)
            // Pipe THETA_TOOL_INPUT into stdin so scripts can read either stdin or $THETA_TOOL_INPUT.
            return "printf '%s' \"\$THETA_TOOL_INPUT\" | $quotedInterp $quotedScript"
        }

        internal fun parseScriptExecutionResult(res: io.github.bytejuno.thetacore.sdk.TerminalExecResult): ToolResult {
            if (res.timedOut) {
                val detail = res.stderr.trim().takeIf { it.isNotEmpty() }?.let { "\nstderr: $it" }.orEmpty()
                return ToolResult("Script timed out$detail", isError = true, effect = ToolEffect.UNKNOWN)
            }
            if (res.cancelled) {
                return ToolResult("Script execution cancelled", isError = true, effect = ToolEffect.UNKNOWN)
            }
            if (res.error != null && res.exitCode == null) {
                return ToolResult(res.error!!, isError = true, effect = ToolEffect.NONE)
            }

            val exitCode = res.exitCode ?: -1
            val rawStdout = res.stdout.trim()
            val rawStderr = res.stderr.trim()

            if (exitCode != 0) {
                val msg = buildString {
                    append("Script exited with code ").append(exitCode)
                    if (rawStderr.isNotEmpty()) append("\nstderr: ").append(rawStderr)
                    if (rawStdout.isNotEmpty()) append("\nstdout: ").append(rawStdout)
                }
                return ToolResult(msg, isError = true, effect = ToolEffect.APPLIED)
            }

            // Try parsing structured ToolResult JSON envelope if stdout is a JSON object with recognized keys.
            if (rawStdout.startsWith("{") && rawStdout.endsWith("}")) {
                val parsed = runCatching { Json.parseToJsonElement(rawStdout).jsonObject }.getOrNull()
                if (parsed != null && ("text" in parsed || "isError" in parsed || "structured" in parsed)) {
                    val text = parsed["text"]?.jsonPrimitive?.contentOrNull ?: rawStdout
                    val isError = parsed["isError"]?.jsonPrimitive?.booleanOrNull ?: false
                    val structured = parsed["structured"]
                    return ToolResult(
                        text = text,
                        structured = structured,
                        isError = isError,
                        effect = ToolEffect.APPLIED,
                    )
                }
            }

            // Plain text fallback: lower barrier for hand-written & agent-written scripts.
            return ToolResult(
                text = if (rawStdout.isNotEmpty()) rawStdout else "(ok)",
                isError = false,
                effect = ToolEffect.APPLIED,
            )
        }
    }
}
