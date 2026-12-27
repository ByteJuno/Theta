package io.github.bytejuno.thetacore.hook

import android.content.Context
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal const val HOOK_STATUS_TOOL_KEY = "host/hook_status"

/** Read-only host tool exposing live Hook state, scope grants, and recent target-process diagnostics. */
internal class HookStatusTool(private val appContext: Context) : Tool {
    override val id = "hook_status"
    override val spec = ToolSpec(
        name = id,
        description = "Inspect published Theta Hook plugins, LSPosed granted scopes, live loaded versions, " +
            "pending-restart/quarantine states, and recent diagnostic logs. Optional hookId or target filters.",
        inputSchema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("hookId") {
                    put("type", "string")
                    put("description", "Optional Hook plugin ID filter")
                }
                putJsonObject("target") {
                    put("type", "string")
                    put("description", "Optional target process/package filter")
                }
                putJsonObject("refresh") {
                    put("type", "boolean")
                    put("description", "Refresh runtime reports (including root fallback for system and app targets)")
                }
            }
            put("additionalProperties", false)
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        val filterId = args["hookId"]?.jsonPrimitive?.takeIf { it.isString }?.contentOrNull?.trim()?.ifBlank { null }
        val filterTarget = args["target"]?.jsonPrimitive?.takeIf { it.isString }?.contentOrNull?.trim()?.ifBlank { null }
        val refresh = args["refresh"]?.jsonPrimitive?.booleanOrNull ?: true
        val statuses = if (refresh) {
            HookHost.refreshRuntimeStatus(appContext)
        } else {
            HookHost.loadRegistry(appContext)
            HookHost.hookStatuses.value
        }
        val filtered = statuses.filter { status ->
            (filterId == null || status.id == filterId) &&
                (filterTarget == null || status.target == filterTarget)
        }
        val scopes = HookHost.grantedScopes.value?.sorted()
        val payload = buildJsonObject {
            put("connected", HookHost.isConnected)
            put(
                "grantedScopes",
                if (scopes == null) JsonNull else buildJsonArray { scopes.forEach { add(JsonPrimitive(it)) } },
            )
            put("currentBootCount", readCurrentBootCount(appContext))
            put(
                "hooks",
                buildJsonArray {
                    for (item in filtered) {
                        add(
                            buildJsonObject {
                                put("id", item.id)
                                put("target", item.target)
                                put("enabled", item.enabled)
                                put("publishedVersionCode", item.publishedVersionCode)
                                put("loadedVersionCode", item.loadedVersionCode?.let(::JsonPrimitive) ?: JsonNull)
                                put("state", item.state.name)
                                put("scopeGranted", item.scopeGranted?.let(::JsonPrimitive) ?: JsonNull)
                                put("requiresReboot", item.requiresReboot)
                                put("keepRunningOnUpdate", item.keepRunningOnUpdate)
                                put("processName", item.processName?.let(::JsonPrimitive) ?: JsonNull)
                                put("pid", item.pid)
                                put("bootCount", item.bootCount)
                                put("updatedAtMillis", item.updatedAtMillis)
                                put("lastError", item.lastError?.let(::JsonPrimitive) ?: JsonNull)
                                put(
                                    "diagnosticLogs",
                                    buildJsonArray { item.diagnosticLogs.forEach { add(JsonPrimitive(it)) } },
                                )
                            },
                        )
                    }
                },
            )
        }
        val summary = if (filtered.isEmpty()) {
            "No matching published Hooks (framework connected=${HookHost.isConnected})."
        } else {
            filtered.joinToString("\n") { item ->
                "${item.id} @ ${item.target}: ${item.state.name} " +
                    "(published v${item.publishedVersionCode}, loaded ${item.loadedVersionCode?.let { "v$it" } ?: "none"})"
            }
        }
        return ToolResult(text = summary, structured = payload, isError = false, effect = ToolEffect.NONE)
    }
}
