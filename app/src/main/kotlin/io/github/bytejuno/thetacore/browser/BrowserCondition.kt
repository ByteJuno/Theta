package io.github.bytejuno.thetacore.browser

import kotlinx.serialization.json.*

/** A read-only condition evaluated in the current main document. No form values are inspected. */
internal class BrowserCondition private constructor(
    private val target: JsonObject,
    val timeoutMs: Int,
    val stableMs: Int,
) {
    companion object {
        val states = listOf("visible", "hidden", "enabled", "present", "absent")
        private val allowed = setOf("action", "selector", "text", "role", "name", "urlContains", "state", "timeoutMs", "stableMs")

        fun parse(args: JsonObject): BrowserCondition {
            require(args.keys.all { it in allowed }) { "Unexpected wait_for parameter" }
            fun string(key: String, limit: Int = 2048): String? {
                if (key !in args) return null
                val field = args[key] as? JsonPrimitive
                require(field?.isString == true && field.content.isNotBlank() && field.content.length <= limit) {
                    "Invalid $key"
                }
                return field.content.trim()
            }
            fun ms(key: String, default: Int, range: IntRange): Int {
                if (key !in args) return default
                val n = (args[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                require(n != null && n in range) { "Invalid $key" }
                return n
            }
            val selector = string("selector")
            val text = string("text")
            val role = string("role", 64)
            val name = string("name")
            val url = string("urlContains")
            require(listOfNotNull(selector, text, role ?: name, url).size == 1) {
                "Choose selector, text, role/name or urlContains"
            }
            val state = string("state", 16)?.lowercase() ?: "visible"
            require(state in states) { "Invalid wait state" }
            require(state != "enabled" || (text == null && url == null)) { "enabled needs an element target" }
            val timeout = ms("timeoutMs", 6000, 100..20_000)
            val stable = ms("stableMs", 0, 0..3000)
            require(stable < timeout) { "stableMs must be less than timeoutMs" }
            val target = buildJsonObject {
                put("state", state)
                selector?.let { put("selector", it) }
                text?.let { put("text", it) }
                role?.let { put("role", it.lowercase()) }
                name?.let { put("name", it) }
                url?.let { put("url", it.lowercase()) }
            }
            return BrowserCondition(target, timeout, stable)
        }
    }

    fun script(): String = """
        (function() {
            var target = $target;
            var state = target.state, negative = state === 'hidden' || state === 'absent';
            function result(found) { return found !== negative ? 'ok' : 'not_found'; }
            function clean(s) { return (s || '').replace(/\s+/g, ' ').trim(); }
            if (target.url) return result(location.href.toLowerCase().includes(target.url));
            if (!document.body) return 'not_found';
            var dom = state === 'present' || state === 'absent';
            if (target.text) {
                var body = document.body;
                var text = dom ? body.textContent : (body.getClientRects().length ? body.innerText : '');
                return result(clean(text).includes(clean(target.text)));
            }
            function visible(el) {
                var box = el.getBoundingClientRect();
                if (!box.width || !box.height || getComputedStyle(el).visibility !== 'visible') return false;
                for (var p = el; p; p = p.parentElement) {
                    if (getComputedStyle(p).opacity === '0') return false;
                }
                return true;
            }
            function role(el) {
                if (el.getAttribute('role')) return el.getAttribute('role').toLowerCase();
                switch (el.tagName) {
                    case 'A': return 'link';
                    case 'BUTTON': return 'button';
                    case 'SELECT': return el.multiple || el.size > 1 ? 'listbox' : 'combobox';
                    case 'TEXTAREA': return 'textbox';
                    case 'INPUT':
                        if (['radio','checkbox'].includes(el.type)) return el.type;
                        if (['button','reset','submit'].includes(el.type)) return 'button';
                        if (el.type === 'search') return 'searchbox';
                        return 'textbox';
                }
                return /^H[1-6]$/.test(el.tagName) ? 'heading' : 'generic';
            }
            function name(el) {
                var ids = clean(el.getAttribute('aria-labelledby'));
                if (ids) {
                    var words = ids.split(' ').map(function(id) {
                        var ref = document.getElementById(id);
                        return ref ? ref.textContent : '';
                    }).join(' ');
                    if (clean(words)) return clean(words);
                }
                var label = el.getAttribute('aria-label');
                if (!label && el.labels && el.labels.length) label = el.labels[0].textContent;
                return clean(label || el.getAttribute('placeholder') || el.textContent || el.title);
            }
            var nodes;
            try {
                nodes = document.querySelectorAll(target.selector ||
                    'a[href],button,input,select,textarea,[role],[contenteditable="true"],h1,h2,h3,h4,h5,h6');
            } catch (_) { return 'invalid_selector'; }
            for (var i = 0; i < nodes.length; i++) {
                var el = nodes[i];
                if (target.role && role(el) !== target.role) continue;
                if (target.name && !name(el).includes(clean(target.name))) continue;
                if (!dom && !visible(el)) continue;
                if (state === 'enabled' && (el.matches(':disabled') || el.closest('[inert],[aria-disabled="true" i]'))) continue;
                return result(true);
            }
            return result(false);
        })()
    """.trimIndent()
}
