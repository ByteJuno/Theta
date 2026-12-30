package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.Extension
import io.github.bytejuno.thetacore.sdk.SessionBridge
import io.github.bytejuno.thetacore.sdk.SubagentRunResult
import io.github.bytejuno.thetacore.sdk.SubagentStatus
import io.github.bytejuno.thetacore.sdk.SubagentTemplate
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import io.github.bytejuno.thetacore.sdk.protocol.BlobRef
import io.github.bytejuno.thetacore.sdk.protocol.blobRef
import io.github.bytejuno.thetacore.sdk.subagentTask
import io.github.bytejuno.thetacore.subagent.SUBAGENT_NOTE_LIMIT
import io.github.bytejuno.thetacore.subagent.TrackedResult
import io.github.bytejuno.thetacore.subagent.manage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineStart
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

internal data class BoundSubagentTemplate(
    val pluginId: String,
    val template: SubagentTemplate,
    val id: String = template.id,
) {
    val toolKey: String get() = "subagent/$id"
}

internal fun validSubagentTemplateId(id: String): Boolean =
    id.isNotBlank() && id.length <= 96 && id.matches(Regex("[A-Za-z0-9._-]+"))

private fun JsonObjectBuilder.contextFlags() {
    putJsonObject("readonly") {
        put("type", "boolean")
        put("description", "Restrict the child to known read-only host tools, even if the template allows more. Applies to this run only.")
    }
    putJsonObject("fork") {
        put("type", "boolean")
        put("description", "Share recent completed parent turns with a new child. Excludes the current turn and attachments. Do not combine with resume_session_id.")
    }
}

/**
 * Built-in general-purpose `host/subagent_run` tool that lets the main agent spawn one or
 * multiple concurrent subagent tasks with custom prompts, templates, models, and tool subsets.
 */
internal class HostSubagentRunTool(
    private val builtin: io.github.bytejuno.thetacore.subagent.BuiltinSubagents? = null,
    private val bridgeProvider: () -> SessionBridge,
) : Tool {
    internal val limits get() = builtin?.preferences?.value
    override val id: String = "subagent_run"

    override val spec: ToolSpec = ToolSpec(
        name = "subagent_run",
        description = "Delegate a focused task with prompt, or batch work in one tasks array. " +
            "Include necessary context, scope and expected evidence in each prompt. Avoid overlapping edits. " +
            "Keep simple or tightly dependent work local unless asked to delegate. Check results and report gaps." +
            if (builtin != null) " Use depends_on for ordered handoffs within tasks. For follow-ups use resume_session_id with a new prompt. Do not delegate recursively." else "",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                if (builtin != null) {
                    putJsonObject("action") {
                        put("type", "string")
                        put("description", "run (default), list, status, result, cancel or send. For resume use run with resume_session_id. Management is restricted to this conversation. " +
                            "list reports completed counts and issueTasks (1-based paused, cancelled or failed tasks, including blocked dependents). Check status before retrying. " +
                            "result returns outputPreview; outputTruncated or reasonTruncated means the corresponding text is incomplete. Use task_number to isolate a task, not to recover an omitted tail.")
                    }
                    putJsonObject("message") {
                        put("type", "string")
                        put("maxLength", SUBAGENT_NOTE_LIMIT)
                        put("description", "Only with action=send, batch_id and 1-based task_number. One nonblank supplement per QUEUED task, appended to its initial prompt if it starts. Live chat only; cannot interrupt a running child.")
                    }
                    putJsonObject("background") {
                        put("type", "boolean")
                        put("description", "Optional foreground-chat submission. Returns a batch ID immediately; end the turn to receive completion wakeup. In-process only, not restartable.")
                    }
                    putJsonObject("batch_id") { put("type", "string") }
                    putJsonObject("task_number") { put("type", "integer"); put("minimum", 1); put("maximum", 64) }
                }
                putJsonObject("prompt") {
                    put("type", "string")
                    put("description", "Prompt for a single subagent task (omit when supplying tasks array).")
                }
                putJsonObject("template_id") {
                    put("type", "string")
                    put("description", "Optional registered SubagentTemplate ID.")
                }
                putJsonObject("system_prompt") {
                    put("type", "string")
                    put("description", "Optional custom system prompt for the subagent.")
                }
                putJsonObject("provider_id") {
                    put("type", "string")
                    put("description", "Optional provider ID override.")
                }
                putJsonObject("model_id") {
                    put("type", "string")
                    put("description", "Optional model ID override.")
                }
                putJsonObject("allowed_tools") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                    put("description", "Optional subset of tool keys allowed for the subagent.")
                }
                putJsonObject("reasoning_level") {
                    put("type", "string")
                }
                putJsonObject("max_steps") {
                    put("type", "integer")
                    put("minimum", 1)
                }
                putJsonObject("input_blobs") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("id") { put("type", "string") }
                            putJsonObject("mimeType") { put("type", "string") }
                            putJsonObject("sizeBytes") { put("type", "integer") }
                        }
                        putJsonArray("required") { add(JsonPrimitive("id")); add(JsonPrimitive("mimeType")); add(JsonPrimitive("sizeBytes")) }
                    }
                }
                if (builtin != null) contextFlags()
                if (builtin != null) putJsonObject("resume_session_id") {
                    put("type", "string")
                    put("description", "Resume a previous child session owned by this conversation. Use only a session ID returned by an earlier task.")
                }
                putJsonObject("tasks") {
                    put("type", "array")
                    put("description", "Multiple subagent tasks, concurrent by default.")
                    putJsonObject("items") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("prompt") { put("type", "string") }
                            putJsonObject("template_id") { put("type", "string") }
                            putJsonObject("system_prompt") { put("type", "string") }
                            putJsonObject("provider_id") { put("type", "string") }
                            putJsonObject("model_id") { put("type", "string") }
                            putJsonObject("allowed_tools") {
                                put("type", "array")
                                putJsonObject("items") { put("type", "string") }
                            }
                            putJsonObject("reasoning_level") { put("type", "string") }
                            putJsonObject("max_steps") { put("type", "integer"); put("minimum", 1) }
                            if (builtin != null) contextFlags()
                            if (builtin != null) putJsonObject("depends_on") {
                                put("type", "array")
                                put("uniqueItems", true)
                                putJsonObject("items") { put("type", "integer"); put("minimum", 1); put("maximum", 63) }
                                put("description", "Earlier task numbers in this batch (1-based, e.g. [1,2] on task 3). " +
                                    "Runs only if all completed. Receives direct output text only (4096 characters shared, possibly truncated), not blobs or history.")
                            }
                            if (builtin != null) putJsonObject("resume_session_id") {
                                put("type", "string")
                                put("description", "Resume a previous child session owned by this conversation.")
                            }
                        }
                        putJsonArray("required") { add(JsonPrimitive("prompt")) }
                    }
                }
            }
        },
        risk = ToolRisk.WRITE,
        parallelSafe = true,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull ?: "run"
        if (action == "send") {
            requireNotNull(builtin)
            require(!env.unattended) { "Sending a supplement requires a live chat" }
            require(args.keys == setOf("action", "batch_id", "task_number", "message")) {
                "send requires only batch_id, task_number and message"
            }
            val batch = requireNotNull((args["batch_id"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }) {
                "batch_id must be a nonblank string"
            }.content
            val number = requireNotNull((args["task_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull) {
                "task_number must be an integer"
            }
            val note = requireNotNull((args["message"] as? JsonPrimitive)?.takeIf { it.isString }) { "message must be a string" }.content
            currentCoroutineContext().ensureActive()
            if (!builtin.offerNote(env.sessionId, batch, number, note)) return ToolResult(
                text = "Not accepted: task unavailable, no longer queued, or already has a supplement. Check status; use resume_session_id only after the child stops.",
                isError = true, effect = ToolEffect.NONE)
            return ToolResult(text = "Supplement queued for task #$number only if it starts. Delivery and completion are not confirmed.",
                effect = ToolEffect.APPLIED)
        }
        require("message" !in args) { "message requires action=send" }
        if (action != "run") {
            requireNotNull(builtin)
            return builtin.manage(env.sessionId, action, args["batch_id"]?.jsonPrimitive?.contentOrNull,
                args["task_number"]?.let { requireNotNull(it.jsonPrimitive.intOrNull).also { n -> require(n in 1..64) } })
        }
        val bridge = bridgeProvider()
        val tasksArray = args["tasks"] as? JsonArray
        require("depends_on" !in args) { "depends_on belongs inside tasks only" }
        val dependencies = tasksArray?.mapIndexed { index, item ->
            val raw = item.jsonObject["depends_on"] ?: return@mapIndexed emptyList<Int>()
            require(builtin != null) { "Dependencies require built-in delegation" }
            require(raw is JsonArray && raw.size <= index) { "depends_on requires an array of distinct earlier task numbers" }
            raw.map { value ->
                val number = (value as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull()
                require(number != null && number in 1..index) { "Task #${index + 1} requires earlier 1-based integer dependencies" }
                number
            }.also { require(it.distinct().size == it.size) { "Duplicate dependency on task #${index + 1}" } }
        }.orEmpty()
        val resumeIds = if (tasksArray != null && tasksArray.isNotEmpty()) {
            tasksArray.map { (it as? JsonObject)?.get("resume_session_id")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        } else {
            listOf(args["resume_session_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf(String::isNotEmpty))
        }
        val requests = if (tasksArray != null && tasksArray.isNotEmpty()) {
            tasksArray.map { element -> parseTaskObject(element.jsonObject, env.sessionId) }
        } else {
            val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim()
            if (prompt.isNullOrEmpty()) {
                return ToolResult(text = "Either 'prompt' or non-empty 'tasks' must be provided.", isError = true, effect = ToolEffect.NONE)
            }
            listOf(parseTaskObject(args, env.sessionId))
        }
        val contexts = childContextOptions(args, tasksArray, resumeIds)
        require(contexts.none { it.readonly || it.fork } || (builtin != null && bridge is HostSessionBridge)) {
            "Child context controls require the built-in host bridge"
        }
        // Freeze before admission. A queued task must never see later parent turns.
        val prefix = if (contexts.any { it.fork }) {
            val runtime = requireNotNull(builtin)
            val turns = (bridge as HostSessionBridge).completedParentTurns(env.sessionId)
            if (turns.isEmpty() || !runtime.preferences.value.reviewFork) turns else {
                val recipients = requests.indices.filter { contexts[it].fork }.associate { it + 1 to requests[it].prompt }
                runtime.forkReviews.select(env, turns, recipients) ?: return ToolResult(
                    text = "History sharing not confirmed. No task started. Do not retry automatically.",
                    isError = true, effect = ToolEffect.NONE)
            }
        } else emptyList()
        currentCoroutineContext().ensureActive()
        if (args["background"]?.jsonPrimitive?.booleanOrNull == true) {
            require(!env.unattended && bridge is HostSessionBridge && builtin != null) { "Background delegation requires a live chat" }
            val parentRun = env.runId
            val keys = bridge.delegationKeys(parentRun)
            return builtin.submit(env.sessionId, env.callId, requests, resumeIds, dependencies) { task, resumeId ->
                bridge.runBuiltinSubagent(parentRun, task, this, resumeId, contexts[taskIndex], prefix, keys)
            }
        }
        val outcomes = if (builtin != null) {
            withSubagentCapacity {
                builtin.runResumable(env.callId, env.sessionId, requests, resumeIds, { env.progress(it) }, dependencies,
                    attended = !env.unattended) { task, resumeId ->
                    if (bridge is HostSessionBridge) bridge.runBuiltinSubagent(env.runId, task, this, resumeId, contexts[taskIndex], prefix)
                    else bridge.runSubagent(task)
                }
            }
        } else if (requests.size == 1) {
            require(resumeIds.singleOrNull() == null) { "Resume is available only for built-in tasks" }
            listOf(bridge.runSubagent(requests.single()))
        } else {
            require(resumeIds.all { it == null }) { "Resume is available only for built-in tasks" }
            bridge.runSubagents(requests)
        }
        return formatSubagentOutcomes(outcomes)
    }

    private fun parseTaskObject(obj: JsonObject, parentSessionId: String): io.github.bytejuno.thetacore.sdk.SubagentTaskRequest {
        val prompt = obj["prompt"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: throw IllegalArgumentException("Subagent task requires a prompt")
        val allowed = (obj["allowed_tools"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            ?.toSet()
        val blobs = parseBlobs(obj["input_blobs"] as? JsonArray)
        return subagentTask(prompt) {
            templateId = obj["template_id"]?.jsonPrimitive?.contentOrNull
            systemPrompt = obj["system_prompt"]?.jsonPrimitive?.contentOrNull
            providerId = obj["provider_id"]?.jsonPrimitive?.contentOrNull
            modelId = obj["model_id"]?.jsonPrimitive?.contentOrNull
            allowedTools = allowed
            reasoningLevel = obj["reasoning_level"]?.jsonPrimitive?.contentOrNull
            maxSteps = obj["max_steps"]?.jsonPrimitive?.intOrNull
            this.parentSessionId = parentSessionId
            inputBlobs = blobs
        }
    }
}

/** Delegation tool auto-registered as `subagent/<template.id>` for a plugin's [SubagentTemplate]. */
internal class SubagentTemplateTool(
    private val template: SubagentTemplate,
    private val bridgeProvider: () -> SessionBridge,
) : Tool {
    // Captured while registration reads spec on the bounded metadata worker. The host
    // orchestration coroutine must never invoke plugin template getters.
    private data class TemplateSnapshot(override val id: String, override val displayName: String,
        override val description: String, override val systemPrompt: String,
        override val preferredProviderId: String?, override val preferredModelId: String?,
        override val allowedTools: Set<String>?, override val reasoningLevel: String?,
        override val maxSteps: Int?) : SubagentTemplate
    private val captured by lazy { TemplateSnapshot(template.id, template.displayName, template.description,
        template.systemPrompt, template.preferredProviderId, template.preferredModelId,
        template.allowedTools?.let { java.util.Collections.unmodifiableSet(LinkedHashSet(it)) }, template.reasoningLevel, template.maxSteps) }
    fun frozenTemplate(): SubagentTemplate = captured
    override val id: String get() = captured.id

    override val spec: ToolSpec by lazy { ToolSpec(
        name = "subagent_${captured.id}",
        description = "${captured.displayName}: ${captured.description}",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("prompt") {
                    put("type", "string")
                    put("description", "Task instructions for subagent ${captured.displayName}.")
                }
                putJsonObject("max_steps") {
                    put("type", "integer")
                    put("minimum", 1)
                }
                putJsonObject("input_blobs") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("id") { put("type", "string") }
                            putJsonObject("mimeType") { put("type", "string") }
                            putJsonObject("sizeBytes") { put("type", "integer") }
                        }
                        putJsonArray("required") { add(JsonPrimitive("id")); add(JsonPrimitive("mimeType")); add(JsonPrimitive("sizeBytes")) }
                    }
                }
            }
            putJsonArray("required") { add(JsonPrimitive("prompt")) }
        },
        risk = ToolRisk.WRITE,
        parallelSafe = true,
    ) }

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim()
        if (prompt.isNullOrEmpty()) {
            return ToolResult(text = "Prompt is required.", isError = true, effect = ToolEffect.NONE)
        }
        val req = subagentTask(prompt) {
            templateId = captured.id
            systemPrompt = captured.systemPrompt
            providerId = captured.preferredProviderId
            modelId = captured.preferredModelId
            allowedTools = captured.allowedTools
            reasoningLevel = captured.reasoningLevel
            maxSteps = args["max_steps"]?.jsonPrimitive?.intOrNull ?: captured.maxSteps
            parentSessionId = env.sessionId
            inputBlobs = parseBlobs(args["input_blobs"] as? JsonArray)
        }
        val outcome = bridgeProvider().runSubagent(req)
        return formatSubagentOutcomes(listOf(outcome))
    }
}

private fun parseBlobs(array: JsonArray?): List<BlobRef> =
    array?.mapNotNull { element ->
        val obj = element as? JsonObject ?: return@mapNotNull null
        val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val mime = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
        val size = obj["sizeBytes"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
        runCatching { blobRef(id, mime, size) }.getOrNull()
    }.orEmpty()

private fun formatSubagentOutcomes(outcomes: List<SubagentRunResult>): ToolResult {
    val structured = buildJsonObject {
        putJsonArray("results") {
            outcomes.forEach { r ->
                add(buildJsonObject {
                    put("sessionId", r.sessionId)
                    put("runId", r.runId)
                    put("status", r.status.name)
                    put("output", r.outputText)
                    put("reason", r.reason)
                    put("steps", r.steps)
                    if (r is TrackedResult) put("activity", r.metrics())
                    putJsonArray("blobs") {
                        r.blobs.forEach { blob ->
                            add(buildJsonObject {
                                put("id", blob.id)
                                put("mimeType", blob.mimeType)
                                put("sizeBytes", blob.sizeBytes)
                            })
                        }
                    }
                })
            }
        }
    }
    val summary = outcomes.mapIndexed { idx, r ->
        val blobNote = if (r.blobs.isEmpty()) "" else "\nBlobs: " + r.blobs.joinToString(", ") { "${it.id} (${it.mimeType}, ${it.sizeBytes}B)" }
        val prefix = if (outcomes.size > 1) "[Subagent #${idx + 1} ${r.status.name} session=${r.sessionId}]\n" else "[Subagent ${r.status.name} session=${r.sessionId}]\n"
        prefix + r.outputText.ifBlank { r.reason } + blobNote
    }.joinToString("\n\n")
    val anyFailed = outcomes.any { it.status == SubagentStatus.FAILED }
    return ToolResult(
        text = summary,
        structured = structured,
        isError = anyFailed,
        effect = ToolEffect.APPLIED,
    )
}

/**
 * Bridges active plugins' [SubagentTemplate] registrations into [FrozenToolCatalog] under
 * `subagent/<templateId>`. Mirrors [PluginToolBridge]'s immediate revocation guarantees.
 */
internal class PluginSubagentBridge(
    private val bridgeProvider: () -> SessionBridge,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onRegistrationError: (pluginId: String, templateId: String, error: Throwable) -> Unit = { _, _, _ -> },
) {
    private class Binding(
        val pluginId: String,
        val version: String,
        val token: Any,
        var active: Boolean = false,
        var closed: Boolean = false,
        var templates: List<RegisteredExtension<SubagentTemplate>> = emptyList(),
        val registeredIds: MutableMap<String, Long> = linkedMapOf(),
        val registrations: MutableMap<String, Any> = linkedMapOf(),
        val frozenTemplates: MutableMap<String, SubagentTemplate> = linkedMapOf(),
        val jobs: MutableMap<Long, Job> = linkedMapOf(),
    )

    private val lock = Any()
    private var catalog: FrozenToolCatalog? = null
    private val plugins = linkedMapOf<String, Binding>()

    fun attachPlugin(pluginId: String, version: String, token: Any) {
        synchronized(lock) {
            plugins.remove(pluginId)?.let(::closeLocked)
            plugins[pluginId] = Binding(pluginId, version, token)
        }
    }

    fun onRegistrationsChanged(
        pluginId: String,
        token: Any,
        entries: List<RegisteredExtension<Extension>>,
        closed: Boolean,
    ) {
        synchronized(lock) {
            val binding = plugins[pluginId] ?: return
            if (binding.token !== token) return
            if (closed) {
                closeLocked(binding)
                plugins.remove(pluginId)
                return
            }
            if (binding.closed) return
            binding.templates = entries.mapNotNull { entry ->
                val template = entry.value as? SubagentTemplate ?: return@mapNotNull null
                RegisteredExtension(entry.id, template, entry.registrationId)
            }
            if (binding.active) reconcileLocked(binding)
        }
    }

    fun activatePlugin(pluginId: String, token: Any) {
        synchronized(lock) {
            val binding = plugins[pluginId] ?: return
            if (binding.token !== token || binding.closed) return
            binding.active = true
            reconcileLocked(binding)
        }
    }

    fun deactivatePlugin(pluginId: String, token: Any) {
        synchronized(lock) {
            val binding = plugins[pluginId] ?: return
            if (binding.token !== token) return
            closeLocked(binding)
            plugins.remove(pluginId)
        }
    }

    fun attachCatalog(target: FrozenToolCatalog) {
        synchronized(lock) {
            catalog = target
            plugins.values.filter { it.active && !it.closed }.forEach(::reconcileLocked)
        }
    }

    fun activeTemplates(): List<BoundSubagentTemplate> = synchronized(lock) {
        plugins.values
            .filter { it.active && !it.closed }
            .flatMap { binding -> binding.templates.mapNotNull { entry ->
                val registration = binding.registrations[entry.id] ?: return@mapNotNull null
                if (binding.registeredIds[entry.id] == entry.registrationId &&
                    catalog?.ownsSubagent(entry.id, binding.pluginId, registration) == true)
                    binding.frozenTemplates[entry.id]?.let { BoundSubagentTemplate(binding.pluginId, it, entry.id) } else null
            } }
    }

    private fun closeLocked(binding: Binding) {
        binding.closed = true
        binding.active = false
        val target = catalog
        binding.registrations.forEach { (id, registration) -> target?.revokeSubagent(id, binding.pluginId, registration) }
        binding.jobs.values.toList().forEach { it.cancel() }
        binding.jobs.clear()
        binding.registeredIds.clear()
        binding.registrations.clear()
        binding.frozenTemplates.clear()
        binding.templates = emptyList()
    }

    private fun reconcileLocked(binding: Binding) {
        val target = catalog ?: return
        val desired = binding.templates.associateBy { it.id }
        val removed = binding.registeredIds.filter { (id, registration) -> desired[id]?.registrationId != registration }.keys
        removed.forEach { id ->
            binding.frozenTemplates.remove(id)
            binding.registeredIds.remove(id)?.let { binding.jobs.remove(it)?.cancel() }
            binding.registrations.remove(id)?.let { target.revokeSubagent(id, binding.pluginId, it) }
        }
        desired.forEach { (templateId, entry) ->
            if (!validSubagentTemplateId(templateId)) {
                onRegistrationError(binding.pluginId, templateId, IllegalArgumentException("Invalid subagent template id"))
                return@forEach
            }
            if (templateId !in binding.registeredIds) {
                binding.registeredIds[templateId] = entry.registrationId
                val registration = Any()
                binding.registrations[templateId] = registration
                val tool = SubagentTemplateTool(entry.value, bridgeProvider)
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (!synchronized(lock) { plugins[binding.pluginId] === binding && binding.active && !binding.closed &&
                                catalog === target && binding.registeredIds[templateId] == entry.registrationId }) return@launch
                        try {
                            target.registerSubagent(templateId, binding.pluginId, binding.version, tool,
                                registration = registration,
                                begin = { reserve -> synchronized(lock) {
                                    if (plugins[binding.pluginId] !== binding || binding.closed || !binding.active ||
                                        catalog !== target || binding.registeredIds[templateId] != entry.registrationId) null
                                    else reserve()
                                } },
                            ) { install ->
                                synchronized(lock) {
                                    if (plugins[binding.pluginId] !== binding || binding.closed || !binding.active ||
                                        catalog !== target || binding.registeredIds[templateId] != entry.registrationId ||
                                        binding.templates.none { it.id == templateId && it.registrationId == entry.registrationId }) null
                                    else install().also {
                                        binding.frozenTemplates[templateId] = tool.frozenTemplate()
                                    }
                                }
                            }
                            return@launch
                        } catch (capacity: MetadataCapacityUnavailableException) {
                            if (target.isBudgetClosed()) return@launch
                            capacity.nextRelease.await()
                            // Retry reservation and publication only while this registration is current.
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            synchronized(lock) {
                                if (binding.registeredIds[templateId] == entry.registrationId) {
                                    binding.registeredIds.remove(templateId)
                                    binding.registrations.remove(templateId)
                                    binding.frozenTemplates.remove(templateId)
                                }
                            }
                            onRegistrationError(binding.pluginId, templateId, error)
                            return@launch
                        }
                    }
                }
                binding.jobs[entry.registrationId] = job
                job.invokeOnCompletion { synchronized(lock) {
                    if (binding.jobs[entry.registrationId] === job) binding.jobs.remove(entry.registrationId)
                } }
                job.start()
            }
        }
    }
}
