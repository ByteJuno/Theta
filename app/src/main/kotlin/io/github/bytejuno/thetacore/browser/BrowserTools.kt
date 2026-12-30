package io.github.bytejuno.thetacore.browser

import io.github.bytejuno.thetacore.sdk.BrowserBridge
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolResult
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.ToolSpec
import io.github.bytejuno.thetacore.sdk.browserAction
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal fun browserBuiltInTools(bridge: BrowserBridge): List<Tool> = listOf(
    BrowserOpenTool(bridge),
    BrowserActTool(bridge),
    BrowserEvalJsTool(bridge),
    BrowserSnapshotTool(bridge),
)

private class BrowserOpenTool(private val bridge: BrowserBridge) : Tool {
    override val id = "browser_open"
    override val spec = ToolSpec(
        name = "browser_open",
        description = "Load a URL in the built-in shared offscreen WebView browser (with native persistent cookies and storage) and wait until rendered.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("url") { put("type", "string"); put("minLength", 1) }
                putJsonObject("waitUntil") {
                    put("type", "string")
                    putJsonArray("enum") { add(JsonPrimitive("load")); add(JsonPrimitive("networkidle")); add(JsonPrimitive("commit")) }
                }
                putJsonObject("timeoutMs") { put("type", "integer"); put("minimum", 500); put("maximum", 120_000) }
            }
            putJsonArray("required") { add(JsonPrimitive("url")) }
        },
        risk = ToolRisk.READ,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 60_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runBrowserTool(ToolEffect.APPLIED) {
        val url = args["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runBrowserTool ToolResult("Missing required 'url' argument", isError = true, effect = ToolEffect.NONE)
        val waitUntil = args["waitUntil"]?.jsonPrimitive?.contentOrNull ?: "load"
        val timeoutMs = args["timeoutMs"]?.jsonPrimitive?.longOrNull ?: 30_000L
        val page = withBrowserStage(bridge, env, BrowserCueKind.NAVIGATE) {
            bridge.open(url, waitUntil = waitUntil, timeoutMs = timeoutMs)
        }
        val structured = browserResult(bridge, page)
        ToolResult("Opened ${page.url} (${page.title.ifBlank { "untitled" }})", structured = structured, effect = ToolEffect.APPLIED)
    }
}

private class BrowserActTool(private val bridge: BrowserBridge) : Tool {
    override val id = "browser_act"
    override val spec = ToolSpec(
        name = "browser_act",
        description = "Interact with the built-in shared browser: click, fill, scroll, back, forward, reload, wait, takeover, or use select_option (one of value, label or index), set_checked (checked), wait_for_selector (selector, timeoutMs), " +
            "wait_for (one of selector, text, role and/or name, urlContains; state defaults to visible; optional stableMs and timeoutMs) and handle_dialog (dialogId, accept). Confirm and prompt acceptance requires the user. Use a CSS selector or a snapshot elementIndex for controls.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("action") {
                    put("type", "string")
                    putJsonArray("enum") {
                        listOf("click", "fill", "type", "scroll", "back", "forward", "reload", "wait", "takeover", "select_option", "set_checked", "wait_for_selector", "wait_for", "handle_dialog").forEach { add(JsonPrimitive(it)) }
                    }
                }
                putJsonObject("selector") { put("type", "string") }
                putJsonObject("elementIndex") { put("type", "integer"); put("minimum", 0) }
                putJsonObject("text") { put("type", "string") }
                putJsonObject("x") { put("type", "integer"); put("minimum", 0) }
                putJsonObject("y") { put("type", "integer"); put("minimum", 0) }
                putJsonObject("direction") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("down", "up", "left", "right").forEach { add(JsonPrimitive(it)) } }
                }
                putJsonObject("amount") { put("type", "integer"); put("minimum", 1) }
                putJsonObject("reason") { put("type", "string") }
                putJsonObject("checked") { put("type", "boolean") }
                putJsonObject("value") { put("type", "string") }
                putJsonObject("label") { put("type", "string") }
                putJsonObject("index") { put("type", "integer"); put("minimum", 0) }
                putJsonObject("timeoutMs") { put("type", "integer"); put("minimum", 100); put("maximum", 20_000) }
                for (key in listOf("role", "name", "urlContains")) {
                    putJsonObject(key) { put("type", "string"); put("maxLength", if (key == "role") 64 else 2048) }
                }
                putJsonObject("state") {
                    put("type", "string")
                    putJsonArray("enum") { BrowserCondition.states.forEach { add(JsonPrimitive(it)) } }
                }
                putJsonObject("stableMs") { put("type", "integer"); put("minimum", 0); put("maximum", 3000) }
                putJsonObject("dialogId") { put("type", "integer"); put("minimum", 1) }
                putJsonObject("accept") { put("type", "boolean") }
            }
            putJsonArray("required") { add(JsonPrimitive("action")) }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runBrowserTool(ToolEffect.APPLIED) {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runBrowserTool ToolResult("Missing required 'action' argument", isError = true, effect = ToolEffect.NONE)
        val base = browserAction(action) {
            selector = args["selector"]?.jsonPrimitive?.contentOrNull
            elementIndex = args["elementIndex"]?.jsonPrimitive?.intOrNull
            text = args["text"]?.jsonPrimitive?.contentOrNull
            x = args["x"]?.jsonPrimitive?.intOrNull
            y = args["y"]?.jsonPrimitive?.intOrNull
            direction = args["direction"]?.jsonPrimitive?.contentOrNull
            amount = args["amount"]?.jsonPrimitive?.intOrNull
            reason = args["reason"]?.jsonPrimitive?.contentOrNull
        }
        if (base.action == "handle_dialog" && env.unattended) {
            return@runBrowserTool ToolResult("Web dialogs require an attended session", isError = true, effect = ToolEffect.NONE)
        }
        val req = try { structuredAction(base, args) } catch (invalid: IllegalArgumentException) {
            return@runBrowserTool ToolResult(invalid.message.orEmpty(), isError = true, effect = ToolEffect.NONE)
        }
        val cueKind = when (req.action) {
            "wait_for_selector", "wait_for" -> BrowserCueKind.SNAPSHOT
            "select_option", "set_checked" -> BrowserCueKind.FILL
            "scroll" -> BrowserCueKind.SCROLL
            "fill", "type" -> BrowserCueKind.FILL
            else -> BrowserCueKind.CLICK
        }
        val effect = if (req.action == "wait_for_selector" || req.action == "wait_for") ToolEffect.NONE else ToolEffect.APPLIED
        val page = try {
            withBrowserStage(bridge, env, cueKind) { bridge.act(req) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) {
            return@runBrowserTool ToolResult(failure.message.orEmpty(), isError = true, effect = effect)
        }
        val structured = browserResult(bridge, page)
        val msg = if (req.action == "takeover") {
            "Foreground manual browser takeover requested for ${page.url.ifBlank { "current page" }}"
        } else {
            "Browser action '${req.action}' completed on ${page.url}"
        }
        ToolResult(msg, structured = structured, effect = effect)
    }
}

private class BrowserEvalJsTool(private val bridge: BrowserBridge) : Tool {
    override val id = "browser_eval_js"
    override val spec = ToolSpec(
        name = "browser_eval_js",
        description = "Evaluate arbitrary JavaScript in the built-in shared browser's active page and return the raw result.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("script") { put("type", "string"); put("minLength", 1) }
            }
            putJsonArray("required") { add(JsonPrimitive("script")) }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runBrowserTool(ToolEffect.APPLIED) {
        val script = args["script"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@runBrowserTool ToolResult("Missing required 'script' argument", isError = true, effect = ToolEffect.NONE)
        val result = withBrowserStage(bridge, env, BrowserCueKind.EVAL) { bridge.evalJs(script) }
        val structured = buildJsonObject { put("result", result) }
        ToolResult(result, structured = structured, effect = ToolEffect.APPLIED)
    }
}

private class BrowserSnapshotTool(private val bridge: BrowserBridge) : Tool {
    override val id = "browser_snapshot"
    override val spec = ToolSpec(
        name = "browser_snapshot",
        description = "Capture a compact snapshot of the built-in shared browser page: readable body text, indexed interactive elements (for click/fill), and optional PNG screenshot.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("includeText") { put("type", "boolean") }
                putJsonObject("includeElements") { put("type", "boolean") }
                putJsonObject("includeScreenshot") { put("type", "boolean") }
                putJsonObject("maxTextChars") { put("type", "integer"); put("minimum", 256); put("maximum", 200_000) }
                putJsonObject("maxElements") { put("type", "integer"); put("minimum", 1); put("maximum", 300) }
            }
            putJsonArray("required") {}
        },
        risk = ToolRisk.READ,
        idempotent = true,
        parallelSafe = false,
        timeoutMs = 30_000L,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult = runBrowserTool(ToolEffect.NONE) {
        val includeText = args["includeText"]?.jsonPrimitive?.booleanOrNull ?: true
        val includeElements = args["includeElements"]?.jsonPrimitive?.booleanOrNull ?: true
        val includeScreenshot = args["includeScreenshot"]?.jsonPrimitive?.booleanOrNull ?: false
        val maxTextChars = args["maxTextChars"]?.jsonPrimitive?.intOrNull ?: 16_000
        val maxElements = args["maxElements"]?.jsonPrimitive?.intOrNull ?: 80
        val snap = withBrowserStage(bridge, env, BrowserCueKind.SNAPSHOT) {
            bridge.snapshot(
                includeText = includeText,
                includeElements = includeElements,
                includeScreenshot = includeScreenshot,
                maxTextChars = maxTextChars,
                maxElements = maxElements,
            )
        }
        val text = buildString {
            append("Page: ${snap.page.url} | ${snap.page.title}")
            if (snap.screenshotPng != null) append(" | screenshot=${snap.screenshotPng!!.size}B")
            if (snap.elements.isNotEmpty()) {
                append("\n--- Interactive elements (${snap.elements.size}) ---")
                snap.elements.forEach { el ->
                    append("\n[${el.index}] <${el.tag}> ${el.text} (${el.selector})")
                    el.href?.let { append(" href=$it") }
                }
            }
            if (snap.text.isNotEmpty()) {
                append("\n--- Text ---\n").append(snap.text)
            }
        }
        val structured = buildJsonObject {
            put("page", browserResult(bridge, snap.page))
            put("text", snap.text)
            put("hasScreenshot", snap.screenshotPng != null)
            snap.screenshotPng?.let { put("screenshotBytes", it.size) }
            put("elements", buildJsonArray {
                snap.elements.forEach { el ->
                    add(buildJsonObject {
                        put("index", el.index)
                        put("tag", el.tag)
                        put("role", el.role)
                        put("text", el.text)
                        put("selector", el.selector)
                        el.href?.let { put("href", it) }
                        el.placeholder?.let { put("placeholder", it) }
                    })
                }
            })
        }
        ToolResult(text, structured = structured, effect = ToolEffect.NONE)
    }
}

private fun browserResult(bridge: BrowserBridge, page: io.github.bytejuno.thetacore.sdk.BrowserPageInfo): JsonObject = buildJsonObject {
    (bridge as? SharedBrowserController)?.state?.value?.dialog?.let { dialog ->
        putJsonObject("dialog") {
            put("dialogId", dialog.id)
            put("kind", dialog.kind.name.lowercase())
            put("site", dialog.site)
            put("message", dialog.message)
        }
    }
    put("url", page.url)
    put("title", page.title)
    put("loading", page.loading)
    put("canGoBack", page.canGoBack)
    put("canGoForward", page.canGoForward)
    put("takeoverActive", page.takeoverActive)
    put("recoverySuspended", page.recoverySuspended)
}

private suspend fun <T> withBrowserStage(
    bridge: BrowserBridge,
    env: ToolEnv,
    kind: BrowserCueKind,
    block: suspend () -> T,
): T = if (bridge is SharedBrowserController) {
    bridge.runAgentAction(env.sessionId, env.runId, kind, block)
} else {
    block()
}

private suspend inline fun runBrowserTool(
    errorEffect: ToolEffect,
    block: suspend () -> ToolResult,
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
