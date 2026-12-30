package io.github.bytejuno.thetacore.browser

import io.github.bytejuno.thetacore.sdk.BrowserActionRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

/** Keep the public bridge binary compatible. Only built-in actions require additional typed fields. */
internal class ControlAction(
    base: BrowserActionRequest,
    val option: String? = null,
    val desired: JsonPrimitive? = null,
    val timeout: Int = 5_000,
    val dialogId: Long? = null,
    val condition: BrowserCondition? = null,
) : BrowserActionRequest by base

internal fun structuredAction(base: BrowserActionRequest, args: JsonObject): BrowserActionRequest {
    fun field(name: String) = args[name] as? JsonPrimitive
    fun bool(name: String) = requireNotNull(field(name)?.takeUnless { it.isString }?.booleanOrNull) { "$name must be boolean" }
    fun target() {
        require("selector" !in args || field("selector")?.isString == true && base.selector != null) { "Invalid selector" }
        require("elementIndex" !in args || field("elementIndex")?.isString == false && base.elementIndex != null) { "Invalid elementIndex" }
        require((base.selector != null) xor (base.elementIndex != null)) { "Provide one selector or elementIndex" }
        require((base.selector?.length ?: 0) <= 2048 && (base.elementIndex ?: 0) >= 0) { "Invalid target" }
    }
    return when (base.action) {
        "set_checked" -> {
            target()
            ControlAction(base, desired = JsonPrimitive(bool("checked")))
        }
        "select_option" -> {
            target()
            val key = requireNotNull(listOf("value", "label", "index").singleOrNull { it in args }) {
                "Provide exactly one of value, label or index"
            }
            val value = requireNotNull(field(key))
            require(if (key == "index") !value.isString && (value.intOrNull ?: -1) >= 0
                else value.isString && value.content.length <= 4096) { "Invalid option" }
            ControlAction(base, key, value)
        }
        "wait_for" -> {
            val condition = BrowserCondition.parse(args)
            ControlAction(base, timeout = condition.timeoutMs, condition = condition)
        }
        "wait_for_selector" -> {
            target()
            require(base.selector != null) { "CSS selector required" }
            val ms = if ("timeoutMs" in args) field("timeoutMs")?.takeUnless { it.isString }?.intOrNull else 5000
            require(ms != null && ms in 100..20_000) { "timeoutMs must be between 100 and 20000" }
            ControlAction(base, timeout = ms)
        }
        "handle_dialog" -> {
            val id = field("dialogId")?.takeUnless { it.isString }?.longOrNull
            require(id != null && id > 0) { "A current dialogId is required" }
            require("text" !in args) { "Only the user can fill a prompt" }
            ControlAction(base, desired = JsonPrimitive(bool("accept")), dialogId = id)
        }
        else -> base
    }
}

internal fun controlScript(action: ControlAction): String {
    action.condition?.let { return it.script() }
    val selector = JsonPrimitive(action.selector ?: "[data-theta-idx=\"${action.elementIndex}\"]")
    val operation = when (action.action) {
        "wait_for_selector" -> "return 'ok';"
        "select_option" -> """
            if (el.tagName !== 'SELECT') return 'expected_select';
            if (el.matches(':disabled')) return 'disabled';
            var target = null;
            for (var i=0; i<el.options.length; i++) {
                var opt = el.options[i];
                if (opt[${JsonPrimitive(action.option)}] === ${action.desired}) {
                    if (target) return 'ambiguous_option';
                    target = opt;
                }
            }
            if (!target) return 'option_not_found';
            if (target.disabled || target.parentElement.disabled) return 'disabled_option';
            if (!target.selected) {
                target.selected = true;
                el.dispatchEvent(new Event('input', {bubbles:true}));
                el.dispatchEvent(new Event('change', {bubbles:true}));
            }
            return target.selected ? 'ok' : 'selection_rejected';
        """
        "set_checked" -> """
            if (el.tagName !== 'INPUT' || !['checkbox','radio'].includes(el.type)) return 'expected_checkable';
            if (el.matches(':disabled')) return 'disabled';
            var requested = ${action.desired};
            if (el.type === 'radio' && !requested && el.checked) return 'select_another_radio';
            if (el.checked !== requested) el.click();
            return el.checked === requested ? 'ok' : 'change_rejected';
        """
        else -> error("Unsupported control")
    }
    return """
        (function(){
            var el;
            try { el = document.querySelector($selector); } catch (_) { return 'invalid_selector'; }
            if (!el) return 'not_found';
            $operation
        })()
    """.trimIndent()
}

internal suspend fun applyControl(
    action: ControlAction,
    nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    evaluate: suspend (String) -> String,
) {
    val script = controlScript(action)
    val condition = action.condition
    val result = if (action.action == "wait_for_selector" || condition != null) {
        val stableMs = condition?.stableMs ?: 0
        withTimeoutOrNull(action.timeout.toLong()) {
            var since: Long? = null
            var current = evaluate(script)
            while (current == "not_found" || current == "ok") {
                var pause = 150L
                if (current == "not_found") {
                    since = null
                } else {
                    val now = nowMs()
                    val start = since ?: now
                    since = start
                    val left = stableMs - (now - start)
                    if (left <= 0) break
                    pause = minOf(pause, left)
                }
                delay(pause)
                current = evaluate(script)
            }
            current
        } ?: if (condition == null) "selector_timeout" else "condition_timeout"
    } else evaluate(script)
    check(result == "ok") { "Browser control failed ($result)" }
}
