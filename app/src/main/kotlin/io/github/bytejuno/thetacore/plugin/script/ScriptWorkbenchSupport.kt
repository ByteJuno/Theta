package io.github.bytejuno.thetacore.plugin.script

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal val SCRIPT_WORKBENCH_LANGS: List<String> = listOf("sh", "py", "js")
internal const val SCRIPT_WORKBENCH_DEFAULT_EXT = "sh"
internal const val SCRIPT_WORKBENCH_DEFAULT_NAME = "my_tool"
internal const val SCRIPT_WORKBENCH_DEFAULT_ARGS = "{}"

internal fun scriptStarterTemplate(ext: String, name: String): String = when (ext) {
    "py" -> """
        |#!/usr/bin/env python3
        |# theta-name: $name
        |# theta-description: Describe what this tool does
        |import json, sys
        |payload = json.loads(sys.stdin.read() or "{}")
        |args = payload.get("args", {})
        |print(json.dumps({"text": f"Hello from $name: {args}"}))
        |""".trimMargin()
    "js" -> """
        |#!/usr/bin/env node
        |// theta-name: $name
        |// theta-description: Describe what this tool does
        |const fs = require("fs");
        |const payload = JSON.parse(fs.readFileSync(0, "utf8") || "{}");
        |console.log(JSON.stringify({ text: `Hello from $name: ${'$'}{JSON.stringify(payload.args || {})}` }));
        |""".trimMargin()
    else -> """
        |#!/bin/sh
        |# theta-name: $name
        |# theta-description: Describe what this tool does
        |echo "Hello from $name"
        |""".trimMargin()
}

internal suspend fun runScriptEntryForTest(
    scriptManager: ScriptPluginManager,
    entry: ManagedScriptEntry,
    argsJson: String,
): ToolResult {
    val parsedArgs: JsonObject = Json.parseToJsonElement(
        argsJson.trim().ifEmpty { SCRIPT_WORKBENCH_DEFAULT_ARGS },
    ).jsonObject
    val (namespace, pair) = if (entry.isZipPackage) {
        val manifestFile = File(entry.path, "theta-plugin.json")
        val manifest = ScriptMetadataParser.parsePackageManifest(manifestFile.readText(Charsets.UTF_8))
        val toolMeta = manifest.tools.first()
        manifest.id to (File(entry.path, toolMeta.entryFile) to toolMeta)
    } else {
        val file = File(entry.path)
        val meta = requireNotNull(ScriptMetadataParser.parseSingleFileMetadata(file)) { "Script metadata unavailable" }
        "local" to (file to meta)
    }
    val tool = scriptManager.runner.createTool(
        namespace = namespace,
        scriptFile = pair.first,
        metadata = pair.second.copy(risk = ToolRisk.READ),
    )
    val env = ToolEnv("script-test", "script-test", "script-test", false, { _, _ -> })
    return tool.call(parsedArgs, env)
}

internal fun copyScriptOutputToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText("script-output", text))
}
