package io.github.bytejuno.thetacore.plugin.script

import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal fun scriptSelfBuiltInTools(manager: ScriptPluginManager): List<Tool> = listOf(
    ScriptWriteTool(manager),
    ScriptListTool(manager),
    ScriptDeleteTool(manager),
)

private class ScriptWriteTool(private val manager: ScriptPluginManager) : Tool {
    override val id = "script_write"
    override val spec = ToolSpec(
        name = "script_write",
        description = "Create or update a local hot-reloadable script tool (.sh, .py, .js) under files/scripts/ and immediately register it as script/local/<name> for the next step.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("name") { put("type", "string"); put("minLength", 1) }
                putJsonObject("language") {
                    put("type", "string")
                    putJsonArray("enum") { add(JsonPrimitive("sh")); add(JsonPrimitive("py")); add(JsonPrimitive("js")) }
                }
                putJsonObject("content") { put("type", "string"); put("minLength", 1) }
                putJsonObject("description") { put("type", "string") }
                putJsonObject("inputSchema") { put("type", "object") }
            }
            putJsonArray("required") {
                add(JsonPrimitive("name"))
                add(JsonPrimitive("language"))
                add(JsonPrimitive("content"))
            }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 15_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runScriptSelfTool(ToolEffect.NONE) {
        val name = args["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runScriptSelfTool ToolResult("Missing required 'name' argument", isError = true, effect = ToolEffect.NONE)
        val lang = args["language"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runScriptSelfTool ToolResult("Missing required 'language' argument", isError = true, effect = ToolEffect.NONE)
        val content = args["content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runScriptSelfTool ToolResult("Missing required 'content' argument", isError = true, effect = ToolEffect.NONE)
        val description = args["description"]?.jsonPrimitive?.contentOrNull
        val inputSchema = args["inputSchema"] as? JsonObject

        val entry = manager.writeLocalScript(
            name = name,
            extension = lang,
            content = content,
            description = description,
            inputSchema = inputSchema,
        )
        val structured = buildJsonObject {
            put("toolKey", entry.toolKey)
            put("name", entry.name)
            put("path", entry.path)
            put("interpreter", entry.interpreter)
            put("enabled", entry.enabled)
        }
        ToolResult(
            text = "Registered hot-reload script tool ${entry.toolKey} at ${entry.path}",
            structured = structured,
            effect = ToolEffect.APPLIED,
        )
    }
}

private class ScriptListTool(private val manager: ScriptPluginManager) : Tool {
    override val id = "script_list"
    override val spec = ToolSpec(
        name = "script_list",
        description = "List all installed script ZIP plugin packages and local hot-reload script tools.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {}
            putJsonArray("required") {}
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = true,
        timeoutMs = 10_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runScriptSelfTool(ToolEffect.NONE) {
        manager.refreshNow()
        val list = manager.entries.value
        val text = if (list.isEmpty()) {
            "No script plugins or local script tools installed."
        } else {
            buildString {
                append("Script tools (${list.size}):")
                list.forEach { e ->
                    append('\n').append(e.toolKey)
                    append(" [").append(if (e.enabled) "enabled" else "disabled").append("]")
                    append(" (").append(e.interpreter).append(") -> ").append(e.path)
                }
            }
        }
        val structured = buildJsonObject {
            put("scripts", buildJsonArray {
                list.forEach { e ->
                    add(buildJsonObject {
                        put("id", e.id)
                        put("name", e.name)
                        put("toolKey", e.toolKey)
                        put("description", e.description)
                        put("path", e.path)
                        put("interpreter", e.interpreter)
                        put("enabled", e.enabled)
                        put("isZipPackage", e.isZipPackage)
                    })
                }
            })
        }
        ToolResult(text, structured = structured, effect = ToolEffect.NONE)
    }
}

private class ScriptDeleteTool(private val manager: ScriptPluginManager) : Tool {
    override val id = "script_delete"
    override val spec = ToolSpec(
        name = "script_delete",
        description = "Delete a local script tool or uninstall a script ZIP plugin package by name, toolKey, path, or package ID and immediately refresh the tool catalog.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("target") { put("type", "string"); put("minLength", 1) }
            }
            putJsonArray("required") { add(JsonPrimitive("target")) }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 15_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runScriptSelfTool(ToolEffect.NONE) {
        val target = args["target"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runScriptSelfTool ToolResult("Missing required 'target' argument", isError = true, effect = ToolEffect.NONE)
        val deleted = manager.deleteLocalScript(target)
        ToolResult(
            text = if (deleted) "Deleted script '$target' and refreshed tool catalog" else "Script '$target' not found",
            isError = !deleted,
            effect = if (deleted) ToolEffect.APPLIED else ToolEffect.NONE,
        )
    }
}

private suspend inline fun runScriptSelfTool(
    errorEffect: ToolEffect,
    block: () -> ToolResult,
): ToolResult = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    ToolResult(
        text = error.message ?: error.javaClass.simpleName,
        isError = true,
        effect = errorEffect,
    )
}
