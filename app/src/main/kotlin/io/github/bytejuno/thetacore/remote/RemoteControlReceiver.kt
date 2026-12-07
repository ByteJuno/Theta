package io.github.bytejuno.thetacore.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal object RemoteControlIntents {
    const val ACTION_SEND_MESSAGE = "io.github.bytejuno.thetacore.action.SEND_MESSAGE"
    const val ACTION_RUN_SUBAGENT = "io.github.bytejuno.thetacore.action.RUN_SUBAGENT"
    const val ACTION_CALL_TOOL = "io.github.bytejuno.thetacore.action.CALL_TOOL"
    const val ACTION_STOP_RUN = "io.github.bytejuno.thetacore.action.STOP_RUN"

    const val EXTRA_SESSION_ID = "sessionId"
    const val EXTRA_PROMPT = "prompt"
    const val EXTRA_TEXT = "text"
    const val EXTRA_SYSTEM_PROMPT = "systemPrompt"
    const val EXTRA_PROVIDER_ID = "providerId"
    const val EXTRA_MODEL_ID = "modelId"
    const val EXTRA_TEMPLATE_ID = "templateId"
    const val EXTRA_TOOL_NAME = "toolName"
    const val EXTRA_ARGS_JSON = "argsJson"
    const val EXTRA_PASSPHRASE = "passphrase"
}

internal data class RemoteIntentCommand(
    val action: String,
    val sessionId: String? = null,
    val prompt: String? = null,
    val systemPrompt: String? = null,
    val providerId: String? = null,
    val modelId: String? = null,
    val templateId: String? = null,
    val toolName: String? = null,
    val argsJson: String? = null,
    val passphrase: String? = null,
)

internal data class RemoteIntentOutcome(
    val accepted: Boolean,
    val reason: String,
    val sessionId: String? = null,
    val detail: String? = null,
)

/**
 * Pure dispatcher for Android Intent/Broadcast external control.
 *
 * Follows docs/DESIGN.md §10 open execution:
 * - Default open execution without passphrase when `config.intentPassphrase` is empty.
 * - Enforces passphrase only when the user explicitly sets one.
 * - Suspended automatically when crash recovery mode is active.
 */
internal class RemoteIntentDispatcher(
    private val configProvider: () -> RemoteControlConfig,
    private val recoverySuspendedProvider: () -> Boolean,
    private val backend: RemoteControlBackend,
) {
    suspend fun dispatch(command: RemoteIntentCommand): RemoteIntentOutcome {
        if (recoverySuspendedProvider()) {
            return RemoteIntentOutcome(false, "recovery_suspended")
        }
        val config = configProvider()
        if (!config.intentEnabled) {
            return RemoteIntentOutcome(false, "intent_disabled")
        }
        if (config.hasIntentPassphrase && command.passphrase?.trim() != config.intentPassphrase.trim()) {
            return RemoteIntentOutcome(false, "passphrase_mismatch")
        }

        return when (command.action) {
            RemoteControlIntents.ACTION_SEND_MESSAGE -> {
                val prompt = command.prompt?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return RemoteIntentOutcome(false, "missing_prompt")
                val targetSessionId = command.sessionId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: backend.createSession(prompt.take(40)).sessionId
                val accepted = backend.sendMessage(
                    targetSessionId,
                    RemoteMessageRequest(
                        text = prompt,
                        systemPrompt = command.systemPrompt,
                        providerId = command.providerId,
                        modelId = command.modelId,
                    ),
                )
                RemoteIntentOutcome(true, "message_dispatched", sessionId = accepted.sessionId, detail = accepted.runId)
            }

            RemoteControlIntents.ACTION_RUN_SUBAGENT -> {
                val prompt = command.prompt?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return RemoteIntentOutcome(false, "missing_prompt")
                val result = backend.runSubagent(command.templateId, prompt, command.systemPrompt)
                RemoteIntentOutcome(true, "subagent_completed", sessionId = result.sessionId, detail = result.outputText)
            }

            RemoteControlIntents.ACTION_CALL_TOOL -> {
                val toolName = command.toolName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return RemoteIntentOutcome(false, "missing_tool_name")
                val args = command.argsJson?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                    runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                        ?: return RemoteIntentOutcome(false, "invalid_args_json")
                } ?: JsonObject(emptyMap())
                val res = backend.callTool(toolName, args)
                RemoteIntentOutcome(!res.isError, if (res.isError) "tool_error" else "tool_ok", detail = res.text)
            }

            RemoteControlIntents.ACTION_STOP_RUN -> {
                val sid = command.sessionId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return RemoteIntentOutcome(false, "missing_session_id")
                val stopped = backend.stopSession(sid)
                RemoteIntentOutcome(stopped, if (stopped) "stopped" else "not_running", sessionId = sid)
            }

            else -> RemoteIntentOutcome(false, "unknown_action")
        }
    }
}

/**
 * Exported BroadcastReceiver enabling Tasker, MacroDroid, ADB (`am broadcast`), shortcuts,
 * and Hook plugins to drive Theta directly.
 */
class RemoteControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        val command = RemoteIntentCommand(
            action = action,
            sessionId = intent.getStringExtra(RemoteControlIntents.EXTRA_SESSION_ID),
            prompt = intent.getStringExtra(RemoteControlIntents.EXTRA_PROMPT)
                ?: intent.getStringExtra(RemoteControlIntents.EXTRA_TEXT),
            systemPrompt = intent.getStringExtra(RemoteControlIntents.EXTRA_SYSTEM_PROMPT),
            providerId = intent.getStringExtra(RemoteControlIntents.EXTRA_PROVIDER_ID),
            modelId = intent.getStringExtra(RemoteControlIntents.EXTRA_MODEL_ID),
            templateId = intent.getStringExtra(RemoteControlIntents.EXTRA_TEMPLATE_ID),
            toolName = intent.getStringExtra(RemoteControlIntents.EXTRA_TOOL_NAME),
            argsJson = intent.getStringExtra(RemoteControlIntents.EXTRA_ARGS_JSON),
            passphrase = intent.getStringExtra(RemoteControlIntents.EXTRA_PASSPHRASE),
        )
        val pending = goAsync()
        receiverScope.launch {
            try {
                val runtime = RemoteControlRuntime.get(context)
                val outcome = runtime.intentDispatcher.dispatch(command)
                Log.i("ThetaRemote", "Intent $action -> accepted=${outcome.accepted} reason=${outcome.reason}")
            } catch (error: Exception) {
                Log.e("ThetaRemote", "Intent $action failed: ${error.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val SUPPORTED_ACTIONS = setOf(
            RemoteControlIntents.ACTION_SEND_MESSAGE,
            RemoteControlIntents.ACTION_RUN_SUBAGENT,
            RemoteControlIntents.ACTION_CALL_TOOL,
            RemoteControlIntents.ACTION_STOP_RUN,
        )
    }
}
