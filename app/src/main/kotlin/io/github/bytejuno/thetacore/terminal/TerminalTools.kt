package io.github.bytejuno.thetacore.terminal

import io.github.bytejuno.thetacore.sdk.TerminalBridge
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import io.github.bytejuno.thetacore.sdk.terminalExecRequest
import io.github.bytejuno.thetacore.workspace.ProjectDirectories
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal data class LinuxHostEnvironment(
    val supportedAbis: List<String> = emptyList(),
    val rootReady: Boolean = false,
    val rootPreviouslyConfirmed: Boolean = false,
)

/** Host callback attaching reactive wakeup watches to a background terminal session. */
internal typealias TerminalBgWatchRegistrar = suspend (
    sessionId: String,
    terminalSessionId: String,
    label: String?,
    notifyOnExit: Boolean,
    notifyAfterSeconds: Int?,
    wakeupPrompt: String?,
    originCallId: String?,
) -> String?

/** Host callback cancelling reactive wakeup watches and pending exit events for stopped terminals. */
internal typealias TerminalBgWatchCanceller = suspend (
    sessionId: String,
    terminalSessionId: String?,
) -> Int

internal fun terminalBuiltInTools(
    bridge: TerminalBridge,
    linuxManager: LinuxEnvironmentManager? = null,
    projects: ProjectDirectories = ProjectDirectories(),
    registerWatch: TerminalBgWatchRegistrar? = null,
    cancelWatch: TerminalBgWatchCanceller? = null,
    hostEnvironmentProvider: () -> LinuxHostEnvironment = { LinuxHostEnvironment() },
): List<Tool> = listOf(
    TerminalExecTool(bridge, projects),
    TerminalBgManageTool(bridge, linuxManager, projects, registerWatch, cancelWatch, hostEnvironmentProvider),
)

private fun parseTerminalMode(raw: String?): TerminalMode = when (raw?.trim()?.lowercase()) {
    null, "", "shell", "local" -> TerminalMode.SHELL
    "linux" -> TerminalMode.LINUX
    "root", "su" -> TerminalMode.ROOT
    "shizuku" -> TerminalMode.SHIZUKU
    else -> throw IllegalArgumentException("Unsupported terminal mode: $raw (expected shell, linux, root, or shizuku)")
}

private fun parseEnvMap(obj: JsonObject?): Map<String, String> {
    if (obj == null) return emptyMap()
    return buildMap {
        obj.forEach { (k, v) ->
            v.jsonPrimitive.contentOrNull?.let { put(k, it) }
        }
    }
}

private class TerminalExecTool(private val bridge: TerminalBridge, private val projects: ProjectDirectories) : Tool {
    override val id = "terminal_exec"
    override val spec = ToolSpec(
        name = "terminal_exec",
        description = "Execute a local command in Shell, on-demand Linux environment, Root, or Shizuku mode. Supports working directory, environment variables, timeout, and guaranteed process-group cleanup on cancel/timeout.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("command") { put("type", "string"); put("minLength", 1) }
                putJsonObject("mode") {
                    put("type", "string")
                    putJsonArray("enum") { add(JsonPrimitive("shell")); add(JsonPrimitive("linux")); add(JsonPrimitive("root")); add(JsonPrimitive("shizuku")) }
                }
                putJsonObject("workingDirectory") { put("type", "string") }
                putJsonObject("environment") { put("type", "object") }
                putJsonObject("timeoutMs") { put("type", "integer"); put("minimum", 100); put("maximum", 600_000) }
            }
            putJsonArray("required") { add(JsonPrimitive("command")) }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 600_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runTerminalTool(ToolEffect.UNKNOWN) {
        val command = args["command"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runTerminalTool ToolResult("Missing required 'command' argument", isError = true, effect = ToolEffect.NONE)
        val mode = parseTerminalMode(args["mode"]?.jsonPrimitive?.contentOrNull)
        val workingDir = args["workingDirectory"]?.jsonPrimitive?.contentOrNull
        val envMap = parseEnvMap(args["environment"] as? JsonObject)
        val timeoutMs = args["timeoutMs"]?.jsonPrimitive?.longOrNull ?: 30_000L

        val plan = TerminalToolPlan(env)
        val request = terminalExecRequest(command) {
            this.mode = mode
            this.workingDirectory = workingDir
            this.environment = envMap
            this.timeoutMs = timeoutMs
        }.inProject(projects.directory(env))
        val res = if (bridge is HostTerminalExecutor) bridge.exec(request, plan) else {
            plan.prepare(mode)
            if (mode == TerminalMode.LINUX) plan.approveLinuxRoot(LinuxRuntimeMode.AUTO)
            bridge.exec(request)
        }
        val text = buildString {
            append("mode=").append(res.mode.name.lowercase())
            plan.backend?.let { append(" backend=").append(it.name.lowercase()) }
            append(" exit=").append(res.exitCode ?: "none")
            if (res.timedOut) append(" [TIMED_OUT]")
            if (res.cancelled) append(" [CANCELLED]")
            if (res.truncated) append(" [TRUNCATED]")
            if (res.error != null) append("\nerror: ").append(res.error)
            if (res.stdout.isNotEmpty()) append("\n--- stdout ---\n").append(res.stdout)
            if (res.stderr.isNotEmpty()) append("\n--- stderr ---\n").append(res.stderr)
        }
        val structured = buildJsonObject {
            put("mode", res.mode.name.lowercase())
            plan.backend?.let { put("backend", it.name.lowercase()) }
            res.exitCode?.let { put("exitCode", it) }
            put("stdout", res.stdout)
            put("stderr", res.stderr)
            put("timedOut", res.timedOut)
            put("cancelled", res.cancelled)
            put("truncated", res.truncated)
            res.error?.let { put("error", it) }
        }
        ToolResult(
            text = text,
            structured = structured,
            isError = !res.isSuccess,
            effect = if (res.timedOut || res.cancelled || res.exitCode == null) ToolEffect.UNKNOWN else ToolEffect.APPLIED,
        )
    }
}

private class TerminalBgManageTool(
    private val bridge: TerminalBridge,
    private val linuxManager: LinuxEnvironmentManager?,
    private val projects: ProjectDirectories,
    private val registerWatch: TerminalBgWatchRegistrar?,
    private val cancelWatch: TerminalBgWatchCanceller?,
    private val hostEnvironmentProvider: () -> LinuxHostEnvironment,
) : Tool {
    override val id = "terminal_bg_manage"
    override val spec = ToolSpec(
        name = "terminal_bg_manage",
        description = "Manage background terminal sessions (start, list, read, write, stop, stop_all), inspect Linux status, built-in distro presets, and host runtime hints (linux_status), or provision an independent external proot runtime (proot_install: url and sha256; proot_configure: path). On start, set notifyOnExit=true (and optionally notifyAfterSeconds) to automatically wake the calling chat session when a non-daemon command exits instead of spin-polling. Linux prefers Root chroot, then proot. Android 10+ W^X may prevent executing downloaded binaries; an executable external path or Root is required. proot is downloaded on demand and never bundled in the APK.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("action") {
                    put("type", "string")
                    putJsonArray("enum") {
                        listOf("start", "list", "read", "write", "stop", "stop_all", "linux_status", "proot_install", "proot_configure").forEach { add(JsonPrimitive(it)) }
                    }
                }
                putJsonObject("sessionId") { put("type", "string") }
                putJsonObject("url") { put("type", "string") }
                putJsonObject("sha256") { put("type", "string") }
                putJsonObject("path") { put("type", "string") }
                putJsonObject("command") { put("type", "string") }
                putJsonObject("label") { put("type", "string") }
                putJsonObject("mode") {
                    put("type", "string")
                    putJsonArray("enum") { add(JsonPrimitive("shell")); add(JsonPrimitive("linux")) }
                }
                putJsonObject("workingDirectory") { put("type", "string") }
                putJsonObject("environment") { put("type", "object") }
                putJsonObject("notifyOnExit") { put("type", "boolean") }
                putJsonObject("notifyAfterSeconds") { put("type", "integer"); put("minimum", 10); put("maximum", 86_400) }
                putJsonObject("isDaemon") { put("type", "boolean") }
                putJsonObject("wakeupPrompt") { put("type", "string"); put("maxLength", 2_000) }
                putJsonObject("input") { put("type", "string") }
                putJsonObject("appendNewline") { put("type", "boolean") }
                putJsonObject("offset") { put("type", "integer"); put("minimum", 0) }
                putJsonObject("maxChars") { put("type", "integer"); put("minimum", 1); put("maximum", 256_000) }
            }
            putJsonArray("required") { add(JsonPrimitive("action")) }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runTerminalTool(ToolEffect.NONE) {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            ?: return@runTerminalTool ToolResult("Missing required 'action' argument", isError = true, effect = ToolEffect.NONE)
        when (action) {
            "proot_install", "proot_configure" -> {
                val manager = linuxManager ?: error("Linux runtime management is unavailable")
                fun required(name: String): String = args[name]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("Action '$action' requires '$name'")
                val state = if (action == "proot_install") manager.installProot(required("url"), required("sha256"))
                    else manager.configureProot(required("path"))
                ToolResult("External proot runtime: ${state.prootPath}", structured = buildJsonObject {
                    state.prootPath?.let { put("prootPath", it) }
                }, effect = ToolEffect.APPLIED)
            }
            "start" -> {
                val command = args["command"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@runTerminalTool ToolResult("Action 'start' requires 'command'", isError = true, effect = ToolEffect.NONE)
                val mode = parseTerminalMode(args["mode"]?.jsonPrimitive?.contentOrNull)
                val workDir = args["workingDirectory"]?.jsonPrimitive?.contentOrNull
                val envMap = parseEnvMap(args["environment"] as? JsonObject)
                val label = args["label"]?.jsonPrimitive?.contentOrNull
                val notifyOnExit = args["notifyOnExit"]?.jsonPrimitive?.booleanOrNull ?: false
                val notifyAfterSeconds = args["notifyAfterSeconds"]?.jsonPrimitive?.intOrNull
                val isDaemon = args["isDaemon"]?.jsonPrimitive?.booleanOrNull ?: false
                val wakeupPrompt = args["wakeupPrompt"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                if (notifyAfterSeconds != null && notifyAfterSeconds !in 10..86_400) {
                    return@runTerminalTool ToolResult("notifyAfterSeconds must be within 10..86400", isError = true, effect = ToolEffect.NONE)
                }
                require(mode == TerminalMode.SHELL || mode == TerminalMode.LINUX) { "Background sessions support SHELL or LINUX mode" }
                val request = terminalExecRequest(command) {
                    this.mode = mode
                    this.workingDirectory = workDir
                    this.environment = envMap
                }.inProject(projects.directory(env))
                val plan = TerminalToolPlan(env)
                val info = if (bridge is HostTerminalExecutor) bridge.startSession(request, label, plan) else {
                    plan.prepare(mode)
                    if (mode == TerminalMode.LINUX) plan.approveLinuxRoot(LinuxRuntimeMode.AUTO)
                    bridge.startSession(request, label)
                }
                val shouldWatch = !env.unattended && !isDaemon && (notifyOnExit || notifyAfterSeconds != null)
                val watchNote = if (shouldWatch) {
                    registerWatch?.invoke(env.sessionId, info.sessionId, info.label, notifyOnExit, notifyAfterSeconds, wakeupPrompt, env.callId)
                } else null
                val structured = buildJsonObject {
                    put("sessionId", info.sessionId)
                    info.label?.let { put("label", it) }
                    put("mode", info.mode.name.lowercase())
                    plan.backend?.let { put("backend", it.name.lowercase()) }
                    put("workingDirectory", info.workingDirectory)
                    put("running", info.running)
                    put("startedAtMillis", info.startedAtMillis)
                    if (shouldWatch) {
                        put("notifyOnExit", notifyOnExit)
                        notifyAfterSeconds?.let { put("notifyAfterSeconds", it) }
                        put("wakeupRegistered", watchNote != null)
                    }
                    if (isDaemon) put("isDaemon", true)
                }
                val message = buildString {
                    append("Started background session ").append(info.sessionId).append(" (").append(info.mode.name.lowercase()).append(')')
                    if (watchNote != null) {
                        append('\n').append(watchNote)
                        append(" Do not spin-poll in a loop; end your turn and wait for the wakeup event.")
                    }
                }
                ToolResult(message, structured = structured, effect = ToolEffect.APPLIED)
            }
            "list" -> {
                val list = bridge.listSessions()
                val text = if (list.isEmpty()) "No background terminal sessions." else buildString {
                    append("Background terminal sessions (${list.size}):")
                    list.forEach { s ->
                        append('\n').append(s.sessionId).append(" [")
                        append(if (s.running) "running" else "exited:${s.exitCode ?: "?"}")
                        append("] mode=").append(s.mode.name.lowercase())
                        s.label?.let { append(" label=").append(it) }
                    }
                }
                val structured = buildJsonObject {
                    put("sessions", buildJsonArray {
                        list.forEach { s ->
                            add(buildJsonObject {
                                put("sessionId", s.sessionId)
                                s.label?.let { put("label", it) }
                                put("mode", s.mode.name.lowercase())
                                (bridge as? HostTerminalExecutor)?.sessionBackend(s.sessionId)?.let { put("backend", it.name.lowercase()) }
                                put("workingDirectory", s.workingDirectory)
                                put("running", s.running)
                                s.exitCode?.let { put("exitCode", it) }
                                put("startedAtMillis", s.startedAtMillis)
                            })
                        }
                    })
                }
                ToolResult(text, structured = structured, effect = ToolEffect.NONE)
            }
            "read" -> {
                val sid = args["sessionId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@runTerminalTool ToolResult("Action 'read' requires 'sessionId'", isError = true, effect = ToolEffect.NONE)
                val offset = args["offset"]?.jsonPrimitive?.longOrNull ?: 0L
                val maxChars = args["maxChars"]?.jsonPrimitive?.intOrNull ?: 65_536
                val chunk = bridge.readSessionOutput(sid, offset = offset, maxChars = maxChars)
                val structured = buildJsonObject {
                    put("sessionId", chunk.sessionId)
                    put("output", chunk.output)
                    put("nextOffset", chunk.nextOffset)
                    put("running", chunk.running)
                    chunk.exitCode?.let { put("exitCode", it) }
                    put("truncated", chunk.truncated)
                }
                val header = "session=${chunk.sessionId} running=${chunk.running} nextOffset=${chunk.nextOffset}"
                ToolResult(if (chunk.output.isEmpty()) header else "$header\n${chunk.output}", structured = structured, effect = ToolEffect.NONE)
            }
            "write" -> {
                val sid = args["sessionId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@runTerminalTool ToolResult("Action 'write' requires 'sessionId'", isError = true, effect = ToolEffect.NONE)
                val input = args["input"]?.jsonPrimitive?.contentOrNull
                    ?: return@runTerminalTool ToolResult("Action 'write' requires 'input'", isError = true, effect = ToolEffect.NONE)
                val newline = args["appendNewline"]?.jsonPrimitive?.booleanOrNull ?: true
                if (bridge is HostTerminalExecutor) bridge.writeSessionInput(sid, input, newline, TerminalToolPlan(env))
                else bridge.writeSessionInput(sid, input, appendNewline = newline)
                ToolResult("Sent ${input.length} char(s) to session $sid", effect = ToolEffect.APPLIED)
            }
            "stop" -> {
                val sid = args["sessionId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@runTerminalTool ToolResult("Action 'stop' requires 'sessionId'", isError = true, effect = ToolEffect.NONE)
                val stopped = bridge.stopSession(sid)
                val cancelledWatches = runCatching { cancelWatch?.invoke(env.sessionId, sid) ?: 0 }.getOrDefault(0)
                val changed = stopped || cancelledWatches > 0
                val summary = when {
                    stopped -> "Stopped session $sid"
                    cancelledWatches > 0 -> "Session $sid already exited; cleared $cancelledWatches pending wakeup(s)"
                    else -> "Session $sid not found"
                }
                ToolResult(summary, isError = !changed, effect = if (changed) ToolEffect.APPLIED else ToolEffect.NONE)
            }
            "stop_all" -> {
                val count = bridge.stopAllSessions()
                runCatching { cancelWatch?.invoke(env.sessionId, null) }
                ToolResult("Stopped $count background terminal session(s)", effect = ToolEffect.APPLIED)
            }
            "linux_status" -> {
                val info = bridge.linuxEnvironment()
                val prootPath = linuxManager?.findProotBinary()?.absolutePath
                val runtimeMode = (linuxManager?.state?.value?.runtimeMode ?: LinuxRuntimeMode.AUTO).name.lowercase()
                val hostEnv = hostEnvironmentProvider()
                val hasRootSignal = hostEnv.rootReady || hostEnv.rootPreviouslyConfirmed
                val recommendedMode = if (hasRootSignal) "root_chroot" else "no_root_proot"
                val arm64Supported = hostEnv.supportedAbis.any {
                    it.equals("arm64-v8a", ignoreCase = true) || it.equals("aarch64", ignoreCase = true)
                }
                val structured = buildJsonObject {
                    put("installed", info.installed)
                    info.profile?.let { put("profile", it) }
                    info.rootfsPath?.let { put("rootfsPath", it) }
                    put("recoverySuspended", info.recoverySuspended)
                    put("availableTools", buildJsonArray { info.availableTools.forEach { add(JsonPrimitive(it)) } })
                    prootPath?.let { put("prootPath", it) }
                    put("prootAvailable", prootPath != null)
                    put("executionPolicy", "root_chroot_then_external_proot")
                    put("runtimeMode", runtimeMode)
                    put("supportedModes", buildJsonArray {
                        LinuxRuntimeMode.entries.forEach { add(JsonPrimitive(it.name.lowercase())) }
                    })
                    put("recommendedMode", recommendedMode)
                    put("rootReady", hostEnv.rootReady)
                    put("rootPreviouslyConfirmed", hostEnv.rootPreviouslyConfirmed)
                    put("supportedAbis", buildJsonArray { hostEnv.supportedAbis.forEach { add(JsonPrimitive(it)) } })
                    if (hostEnv.supportedAbis.isNotEmpty()) {
                        put("arm64Supported", arm64Supported)
                    }
                    put("availableProfiles", buildJsonArray {
                        DEFAULT_LINUX_PROFILES.forEach { preset ->
                            add(buildJsonObject {
                                put("id", preset.id)
                                put("displayName", preset.displayName)
                                put("defaultArchiveUrl", preset.defaultArchiveUrl)
                                put("defaultSha256", preset.defaultSha256)
                                put("arch", "arm64/aarch64")
                                put("licenseNotice", preset.licenseNotice)
                            })
                        }
                    })
                }
                val statusLine = if (info.installed) {
                    "Linux env installed (profile=${info.profile}, tools=${info.availableTools.joinToString()})"
                } else {
                    "Linux env not installed (recoverySuspended=${info.recoverySuspended})"
                }
                val hostSummary = buildList {
                    add("runtimeMode=$runtimeMode")
                    add("recommendedMode=$recommendedMode")
                    add("rootReady=${hostEnv.rootReady}")
                    if (hostEnv.rootPreviouslyConfirmed && !hostEnv.rootReady) add("rootPreviouslyConfirmed=true")
                    add("prootAvailable=${prootPath != null}")
                    if (hostEnv.supportedAbis.isNotEmpty()) add("abis=${hostEnv.supportedAbis.joinToString(",")}")
                }.joinToString(", ")
                val presetsSummary = DEFAULT_LINUX_PROFILES.joinToString("; ") { "${it.id} (${it.displayName})" }
                val text = "$statusLine\nHost: $hostSummary\nBuilt-in presets (arm64/aarch64): $presetsSummary"
                ToolResult(text, structured = structured, effect = ToolEffect.NONE)
            }
            else -> ToolResult("Unsupported action: $action", isError = true, effect = ToolEffect.NONE)
        }
    }
}

private suspend inline fun runTerminalTool(
    errorEffect: ToolEffect,
    block: suspend () -> ToolResult,
): ToolResult = try {
    block()
} catch (denied: TerminalAdmissionDenied) {
    ToolResult(denied.message.orEmpty(), isError = true, effect = ToolEffect.NONE)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    ToolResult(
        text = error.message ?: error.javaClass.simpleName,
        isError = true,
        effect = errorEffect,
    )
}
