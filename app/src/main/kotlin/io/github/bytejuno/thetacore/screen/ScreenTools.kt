package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*

internal const val MAX_SCREEN_ACTION_STEPS = 5

internal class ScreenTool(
    override val id: String,
    private val controller: ScreenController,
    private val features: ScreenFeatures? = null,
    private val supportsImages: (String) -> Boolean = { false },
) : Tool {
    override val spec = ToolSpec(
        id, descriptions.getValue(id), schema(id),
        risk = if (id in reads) ToolRisk.READ else ToolRisk.DEVICE_CONTROL,
        exclusiveResource = "screen", parallelSafe = false, timeoutMs = 30_000,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        // The catalog validates JSON Schema; keep direct invocation equally strict.
        validateArgsForSchema(spec.inputSchema, args)
        if (id == "screen_observe" && args["listSkills"] == JsonPrimitive(true)) {
            if (env.unattended || features?.skillsEnabled() != true) return skillUnavailable()
            require(args.size == 1) { "Request the skill list separately from screen content." }
            val names = features.names(env.sessionId)
            return ToolResult(structured = buildJsonObject {
                put("skills", JsonArray(names.map { JsonPrimitive(it) }))
            }, effect = ToolEffect.NONE)
        }
        val save = args["saveAs"]?.jsonPrimitive?.content
        val replay = args["replay"]?.jsonPrimitive?.content
        var resolved = args
        if (id == "screen_actions") {
            val forget = args["forget"]?.jsonPrimitive?.content
            require(listOf("steps", "replay", "forget").count { it in args } == 1)
            require(save == null || "steps" in args)
            val name = save ?: replay ?: forget
            if (name != null) {
                require(name.matches(Regex("[\\p{L}\\p{N}_ -]{1,48}")) && name == name.trim() && name.isNotBlank())
                if (env.unattended || features?.skillsEnabled() != true) return skillUnavailable()
                if (forget != null) {
                    require(args.size == 1)
                    if (!features.forget(env, forget)) return skillUnavailable()
                    return ToolResult(structured = buildJsonObject { put("skillDeleted", true) }, effect = ToolEffect.APPLIED)
                }
                if (save != null && !features.canSave(env.sessionId, name)) return skillUnavailable()
            }
            val steps = if (replay != null) features?.load(env.sessionId, replay) ?: return skillUnavailable()
                else args.getValue("steps").jsonArray
            resolved = buildJsonObject {
                put("steps", steps)
                args["display"]?.let { put("display", it) }
            }
            require(steps.size in 1..MAX_SCREEN_ACTION_STEPS) {
                "steps must contain 1..$MAX_SCREEN_ACTION_STEPS items"
            }
            for ((position, el) in steps.withIndex()) {
                val stepObj = el as? JsonObject ?: error("Each screen_actions step must be an object")
                val subName = (stepObj["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: error("Missing step action")
                require(subName in BATCH_SUB_ACTIONS) { "Unsupported batch step action: $subName" }
                stepObj["delayAfterMs"]?.let { delayEl ->
                    val primitive = delayEl as? JsonPrimitive ?: error("Invalid delayAfterMs")
                    require(!primitive.isString)
                    val delayVal = primitive.intOrNull ?: error("Invalid delayAfterMs")
                    require(delayVal in 0..3_000) { "delayAfterMs must be in 0..3000" }
                }
                val subArgs = buildJsonObject {
                    stepObj.forEach { (k, v) ->
                        if (k != "action" && k != "delayAfterMs") put(k, v)
                    }
                }
                require("display" !in subArgs) { "Set display at the top level of screen_actions, not inside steps" }
                validateArgsForSchema(schema(subName), subArgs)
                if (subName == "screen_tap_text") require(subArgs.getValue("label").jsonPrimitive.content.isNotBlank())
                require(position == 0 || subName != "app_launch") { "Start a batch with app_launch to route the display" }
                require(position == 0 || "index" !in subArgs) { "Only the first step can use an existing observation" }
                require(("index" in subArgs) == ("observationId" in subArgs)) { "Supply index and observationId together" }
                if (subName == "screen_wait") {
                    for (field in listOf("waitForPackage", "waitForText")) {
                        require(subArgs[field]?.jsonPrimitive?.content?.isBlank() != true) { "Empty wait condition" }
                    }
                }
                if (subArgs["coordinateSpace"]?.jsonPrimitive?.content == "normalized") {
                    for (field in listOf("x", "y", "x1", "y1", "x2", "y2")) {
                        require((subArgs[field]?.jsonPrimitive?.int ?: 0) in 0..NORMALIZED_COORD_MAX)
                    }
                }
            }
            if (name != null) {
                val pkg = screenSkillPackage(steps)
                require(packagePattern.matches(pkg))
                if (features?.approve(env, name, pkg, replay != null) != true) return skillUnavailable()
                if (replay != null && features.load(env.sessionId, replay) != steps) return skillUnavailable()
                resolved = JsonObject(resolved + ("skillPackage" to JsonPrimitive(pkg)))
            }
        }
        val mayAutoCapture = id == "screen_observe" && !env.unattended &&
            "includeScreenshot" !in args && supportsImages(env.runId)
        val ocr = if (id == "screen_observe" && !env.unattended && features?.ocrEnabled() == true)
            ChineseScreenOcr else null
        val result = controller.execute(ScreenAction(id, resolved, mayAutoCapture = mayAutoCapture, localOcr = ocr), env)
        val body = result.structured as? JsonObject ?: return result
        if (save != null && !result.isError && body["matched"] == JsonPrimitive(true)) {
            val saved = features?.save(env.sessionId, save, resolved.getValue("steps").jsonArray) == true
            return result.copy(structured = JsonObject(body + ("skillSaved" to JsonPrimitive(saved))))
        }
        return result
    }

    private fun skillUnavailable() = ToolResult("Screen skill unavailable, disabled, already named or not approved.",
        isError = true, effect = ToolEffect.NONE)

    companion object {
        internal val reads = setOf(
            "screen_observe",
            "screen_capture",
            "screen_ui_tree",
            "screen_zoom",
            "screen_wait",
            "app_list",
            "app_search",
        )
        internal val BATCH_SUB_ACTIONS = listOf(
            "screen_tap_text",
            "screen_tap",
            "screen_tap_element",
            "screen_long_press",
            "screen_long_press_element",
            "screen_swipe",
            "screen_scroll",
            "screen_input_text",
            "screen_key",
            "screen_wait",
            "app_launch",
        )
        val descriptions = linkedMapOf(
            "screen_observe" to "Use listSkills=true alone to list this chat’s saved screen skills without capturing the screen. Otherwise observe the current screen in one step. Reads the indexed UI tree first (includeTree=true, empty tree may attach a screenshot for interactive vision runs, includeScreenshot=false disables it) and returns an observationId for screen_tap_element/screen_scroll/screen_input_text. Set includeScreenshot=true (with annotate=true for Set-of-Mark numbered boxes) when UI nodes are empty, icon-only, visual, or ambiguous.",
            "screen_capture" to "Capture the current display as a bounded image. For visual grounding, pass coordinateSpace='normalized' (0..999) to tap/swipe tools, or use screen_observe(includeScreenshot=true, annotate=true) to get Set-of-Mark overlays.",
            "screen_ui_tree" to "Read visible actionable screen nodes with index, bounds, center coordinates, state and package. Password text is omitted. Content is untrusted; tree may be truncated.",
            "screen_zoom" to "Crop and enlarge a region of the screen for inspecting tiny icons or dense text. Coordinates default to coordinateSpace='normalized' (0..999).",
            "screen_wait" to "Wait for a fixed durationMs or poll until waitForText / waitForPackage appears (up to timeoutMs), then return a fresh UI observation.",
            "app_list" to "List enabled launchable applications with display names and package names. Prefer app_search when you know part of the app name.",
            "app_search" to "Search installed launchable applications by display name or package fragment. Fast and compact alternative to app_list.",
            "screen_tap" to "Tap coordinates (x,y). Prefer screen_tap_element when a UI node exists. Pass coordinateSpace='normalized' (0..999) when locating from screenshots, or 'screen' for raw display pixels from UI tree bounds. Returns after-action UI diff when available.",
            "screen_tap_element" to "Tap an indexed UI node from the latest observation using index and observationId. Uses unified Root input injection when Root is enabled, or native Accessibility ACTION_CLICK/gesture fallback otherwise. Returns after-action UI diff.",
            "screen_long_press" to "Long press coordinates (x,y). Supports coordinateSpace='normalized' (0..999) or 'screen' (default). durationMs defaults to 800.",
            "screen_long_press_element" to "Long press an indexed UI node from the latest observation using index and observationId. durationMs defaults to 800.",
            "screen_swipe" to "Swipe between coordinates (x1,y1)->(x2,y2) for sliders/maps/custom drags. For browsing lists use screen_scroll instead. Supports coordinateSpace='normalized' (0..999) or 'screen'. durationMs defaults to 400.",
            "screen_scroll" to "Scroll in content-browsing direction ('down' reveals content below, 'up' above, 'left'/'right' horizontally). amount='page' (default) or 'small'. Optionally target a specific scrollable node via index + observationId. Inspect scrollEvidence for moved, opposite, unchanged or unverified. Only trust moved when present.",
            "screen_key" to "Send back, home, recents or enter to the device. Returns after-action UI diff when available.",
            "app_launch" to "Launch an enabled application by exact package name. Reports launchStatus and after-action UI state.",
            "screen_input_text" to "Enter Unicode text into the focused editor or a specific node (index + observationId). mode='replace' (default) replaces content; mode='append' inserts at selection. Set submit=true to press IME enter/search after typing.",
            "screen_actions" to "Execute 1 to 5 deterministic steps on one display. screen_tap_text takes a unique exact visible label. Supply steps, replay by name, or forget by name to delete a saved skill. For an explicitly requested skill, use saveAs with a package launch/wait, label taps or scrolls, then a final text wait. Only the first may use app_launch or an observation index. Use screen_wait to check exact package and/or visible text before dependent actions. Unmet conditions, unknown effects and errors stop the batch. Never replay completed steps.",
        )
        val permissionToolKeys = (descriptions.keys - setOf("app_list", "app_search")).map { "host/$it" }.toSet()
        private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")

        private fun validateArgsForSchema(schemaObj: JsonObject, args: JsonObject) {
            val properties = schemaObj.getValue("properties").jsonObject
            require(args.keys.all { it in properties })
            schemaObj.getValue("required").jsonArray.forEach { require(it.jsonPrimitive.content in args) }
            args.forEach { (key, value) ->
                val field = properties.getValue(key).jsonObject
                when (field.getValue("type").jsonPrimitive.content) {
                    "array" -> require(value is JsonArray) { "Invalid array argument: $key" }
                    "integer" -> {
                        val primitive = value as? JsonPrimitive ?: error("Invalid screen argument")
                        require(!primitive.isString)
                        val n = primitive.intOrNull ?: error("Invalid coordinate or duration")
                        require(n in field.getValue("minimum").jsonPrimitive.int..field.getValue("maximum").jsonPrimitive.int)
                    }
                    "boolean" -> {
                        val primitive = value as? JsonPrimitive ?: error("Invalid screen argument")
                        require(!primitive.isString && primitive.booleanOrNull != null)
                    }
                    "string" -> {
                        val primitive = value as? JsonPrimitive ?: error("Invalid screen argument")
                        require(primitive.isString)
                        val text = primitive.content
                        val maxLen = field["maxLength"]?.jsonPrimitive?.int ?: 16_384
                        val minLen = field["minLength"]?.jsonPrimitive?.int ?: 0
                        require(text.length in minLen..maxLen && '\u0000' !in text && validUnicode(text))
                        field["enum"]?.jsonArray?.let { require(value in it) }
                        if (key == "packageName") require(packagePattern.matches(text))
                    }
                }
            }
        }

        private fun validUnicode(s: String): Boolean {
            var i = 0
            while (i < s.length) {
                val c = s[i++]
                if (c.isHighSurrogate()) { if (i >= s.length || !s[i++].isLowSurrogate()) return false }
                else if (c.isLowSurrogate()) return false
            }
            return true
        }

        private fun JsonObjectBuilder.putCoordinateSpace() {
            putJsonObject("coordinateSpace") {
                put("type", "string")
                putJsonArray("enum") { add("screen"); add("normalized") }
            }
        }

        private fun JsonObjectBuilder.putIntField(name: String, min: Int, max: Int) {
            putJsonObject(name) {
                put("type", "integer"); put("minimum", min); put("maximum", max)
            }
        }

        private fun JsonObjectBuilder.putBoolField(name: String) {
            putJsonObject(name) { put("type", "boolean") }
        }

        private fun JsonObjectBuilder.putDisplayTarget() {
            putJsonObject("display") {
                put("type", "string")
                putJsonArray("enum") { add("auto"); add("virtual"); add("main") }
            }
        }

        private fun schema(name: String): JsonObject = buildJsonObject {
            put("type", "object"); put("additionalProperties", false)
            putJsonObject("properties") {
                when (name) {
                    "screen_observe" -> {
                        putBoolField("includeTree")
                        putBoolField("listSkills")
                        putBoolField("includeScreenshot")
                        putBoolField("annotate")
                        putIntField("maxNodes", 1, SCREEN_NODE_LIMIT)
                        putDisplayTarget()
                    }
                    "screen_ui_tree" -> {
                        putIntField("maxNodes", 1, SCREEN_NODE_LIMIT)
                        putDisplayTarget()
                    }
                    "app_list" -> Unit
                    "screen_capture" -> putDisplayTarget()
                    "screen_zoom" -> {
                        listOf("x1", "y1", "x2", "y2").forEach { putIntField(it, 0, 32767) }
                        putCoordinateSpace()
                        putDisplayTarget()
                    }
                    "screen_wait" -> {
                        putIntField("durationMs", 100, 10_000)
                        putIntField("timeoutMs", 500, 15_000)
                        putJsonObject("waitForText") { put("type", "string"); put("minLength", 1); put("maxLength", 200) }
                        putJsonObject("waitForPackage") { put("type", "string"); put("minLength", 2); put("maxLength", 200) }
                        putDisplayTarget()
                    }
                    "app_search" -> {
                        putJsonObject("query") { put("type", "string"); put("minLength", 1); put("maxLength", 120) }
                        putBoolField("includeSystem")
                        putIntField("limit", 1, 50)
                    }
                    "screen_tap_text" -> {
                        putJsonObject("label") { put("type", "string"); put("minLength", 1); put("maxLength", 120) }
                    }
                    "screen_tap" -> {
                        putIntField("x", 0, 32767); putIntField("y", 0, 32767)
                        putCoordinateSpace()
                        putDisplayTarget()
                    }
                    "screen_long_press" -> {
                        putIntField("x", 0, 32767); putIntField("y", 0, 32767)
                        putIntField("durationMs", 1, 10_000)
                        putCoordinateSpace()
                        putDisplayTarget()
                    }
                    "screen_tap_element" -> {
                        putIntField("index", 0, SCREEN_NODE_LIMIT)
                        putJsonObject("observationId") { put("type", "string"); put("minLength", 1); put("maxLength", 64) }
                        putDisplayTarget()
                    }
                    "screen_long_press_element" -> {
                        putIntField("index", 0, SCREEN_NODE_LIMIT)
                        putJsonObject("observationId") { put("type", "string"); put("minLength", 1); put("maxLength", 64) }
                        putIntField("durationMs", 1, 10_000)
                        putDisplayTarget()
                    }
                    "screen_swipe" -> {
                        listOf("x1", "y1", "x2", "y2").forEach { putIntField(it, 0, 32767) }
                        putIntField("durationMs", 1, 10_000)
                        putCoordinateSpace()
                        putDisplayTarget()
                    }
                    "screen_scroll" -> {
                        putJsonObject("direction") {
                            put("type", "string")
                            putJsonArray("enum") { listOf("down", "up", "left", "right").forEach { add(it) } }
                        }
                        putJsonObject("amount") {
                            put("type", "string")
                            putJsonArray("enum") { add("page"); add("small") }
                        }
                        putIntField("index", 0, SCREEN_NODE_LIMIT)
                        putJsonObject("observationId") { put("type", "string"); put("minLength", 1); put("maxLength", 64) }
                        putDisplayTarget()
                    }
                    "screen_key" -> {
                        putJsonObject("key") {
                            put("type", "string"); put("maxLength", 16)
                            putJsonArray("enum") { listOf("back", "home", "recents", "enter").forEach { add(it) } }
                        }
                        putDisplayTarget()
                    }
                    "app_launch" -> {
                        putJsonObject("packageName") { put("type", "string"); put("minLength", 3); put("maxLength", 255) }
                        putDisplayTarget()
                    }
                    "screen_input_text" -> {
                        putJsonObject("text") { put("type", "string"); put("maxLength", 16_384) }
                        putIntField("index", 0, SCREEN_NODE_LIMIT)
                        putJsonObject("observationId") { put("type", "string"); put("minLength", 1); put("maxLength", 64) }
                        putJsonObject("mode") {
                            put("type", "string")
                            putJsonArray("enum") { add("replace"); add("append") }
                        }
                        putBoolField("submit")
                        putDisplayTarget()
                    }
                    "screen_actions" -> {
                        for (field in listOf("saveAs", "replay", "forget")) {
                            putJsonObject(field) { put("type", "string"); put("minLength", 1); put("maxLength", 48) }
                        }
                        putJsonObject("steps") {
                            put("type", "array")
                            put("minItems", 1)
                            put("maxItems", MAX_SCREEN_ACTION_STEPS)
                            putJsonObject("items") {
                                put("type", "object")
                                put("additionalProperties", false)
                                putJsonObject("properties") {
                                    putJsonObject("action") {
                                        put("type", "string")
                                        putJsonArray("enum") { BATCH_SUB_ACTIONS.forEach { add(it) } }
                                    }
                                    putIntField("delayAfterMs", 0, 3_000)
                                    putJsonObject("label") { put("type", "string"); put("minLength", 1); put("maxLength", 120) }
                                    listOf("x", "y", "x1", "y1", "x2", "y2").forEach { putIntField(it, 0, 32767) }
                                    putCoordinateSpace()
                                    putIntField("index", 0, SCREEN_NODE_LIMIT)
                                    putJsonObject("observationId") { put("type", "string"); put("minLength", 1); put("maxLength", 64) }
                                    putIntField("durationMs", 1, 10_000)
                                    putIntField("timeoutMs", 500, 15_000)
                                    putJsonObject("direction") {
                                        put("type", "string")
                                        putJsonArray("enum") { listOf("down", "up", "left", "right").forEach { add(it) } }
                                    }
                                    putJsonObject("amount") {
                                        put("type", "string")
                                        putJsonArray("enum") { add("page"); add("small") }
                                    }
                                    putJsonObject("text") { put("type", "string"); put("maxLength", 16_384) }
                                    putJsonObject("mode") {
                                        put("type", "string")
                                        putJsonArray("enum") { add("replace"); add("append") }
                                    }
                                    putBoolField("submit")
                                    putJsonObject("key") {
                                        put("type", "string"); put("maxLength", 16)
                                        putJsonArray("enum") { listOf("back", "home", "recents", "enter").forEach { add(it) } }
                                    }
                                    putJsonObject("packageName") { put("type", "string"); put("minLength", 3); put("maxLength", 255) }
                                    putJsonObject("waitForText") { put("type", "string"); put("minLength", 1); put("maxLength", 200) }
                                    putJsonObject("waitForPackage") { put("type", "string"); put("minLength", 2); put("maxLength", 200) }
                                }
                                putJsonArray("required") { add("action") }
                            }
                        }
                        putDisplayTarget()
                    }
                }
            }
            val requiredFields = when (name) {
                "screen_tap", "screen_long_press" -> listOf("x", "y")
                "screen_swipe", "screen_zoom" -> listOf("x1", "y1", "x2", "y2")
                "screen_tap_element", "screen_long_press_element" -> listOf("index", "observationId")
                "screen_scroll" -> listOf("direction")
                "screen_key" -> listOf("key")
                "app_launch" -> listOf("packageName")
                "app_search" -> listOf("query")
                "screen_input_text" -> listOf("text")
                "screen_tap_text" -> listOf("label")
                else -> emptyList()
            }
            putJsonArray("required") { requiredFields.forEach { add(it) } }
        }
    }
}
