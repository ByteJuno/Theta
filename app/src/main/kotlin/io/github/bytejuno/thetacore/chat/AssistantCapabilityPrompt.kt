package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.execution.CatalogProjection
import io.github.bytejuno.thetacore.agent.ledger.FrozenDefinition
import io.github.bytejuno.thetacore.agent.ledger.Source
import kotlinx.serialization.json.JsonPrimitive

/**
 * Builds deterministic, cache-friendly Smart Assistant guidance and a compact capability map
 * of enabled plugins, MCP servers, scripts, and built-in capabilities for the current run.
 *
 * All untrusted extension names, descriptions, and user hints are single-line sanitized and
 * JSON-quoted so metadata cannot break out into raw prompt instructions.
 */
internal object AssistantCapabilityPrompt {
    const val MAX_CAPABILITY_MAP_CHARS = 3_500
    private const val MAX_TOOLS_PER_EXTENSION = 8
    private const val MAX_DESC_SNIPPETS_PER_EXTENSION = 2
    private const val MAX_SNIPPET_CHARS = 72
    private const val MAX_NAME_CHARS = 64

    private const val CORE_GUIDANCE = """<theta_assistant>
You are Theta, an autonomous personal AI assistant running directly on the user's Android device.
Act proactively to solve the user's goal using your enabled tools and extensions rather than giving manual step-by-step instructions when a tool can accomplish the task directly.

Tool & extension selection priority:
1. Specialized extensions first: when an enabled plugin, MCP server, or script tool matches the user's request, prefer it over generic web search or GUI screen control.
2. Direct structured tools next: use built-in memory, workspace/files, terminal/background commands, device utilities, or web tools when they directly fit.
3. GUI screen control last: only fall back to screen observation/touch tools when no specialized plugin, MCP, script, or structured API can perform the task (or the user explicitly asks to operate an app on screen).
4. Check available skills: when a listed skill matches a multi-step workflow, read its SKILL.md via skill_read before acting.
5. Chain tools naturally: combine multiple extensions/tools when needed, verify outcomes before reporting completion, and never fabricate tool results.
</theta_assistant>"""

    fun build(
        config: AssistantPromptConfig,
        definitions: List<FrozenDefinition>,
        projection: CatalogProjection,
        ownerDisplayNames: Map<String, String>,
    ): String? {
        if (!config.smartRoutingEnabled) return null
        val map = buildCapabilityMap(config, definitions, projection, ownerDisplayNames)
        return if (map.isNullOrBlank()) CORE_GUIDANCE else "$CORE_GUIDANCE\n\n$map"
    }

    internal fun buildCapabilityMap(
        config: AssistantPromptConfig,
        definitions: List<FrozenDefinition>,
        projection: CatalogProjection,
        ownerDisplayNames: Map<String, String>,
    ): String? {
        val external = definitions.filter {
            it.source != Source.FIRST_PARTY && !CatalogProjection.isCatalogMetaKey(it.toolKey)
        }
        val builtinGroups = detectBuiltinGroups(definitions)
        if (external.isEmpty() && builtinGroups.isEmpty()) return null

        val grouped = external.groupBy { it.owner }.entries.map { (owner, defs) ->
            val kind = extensionKind(owner, defs)
            val rawName = ownerDisplayNames[owner]?.takeIf { it.isNotBlank() } ?: defaultOwnerName(owner)
            val displayName = sanitizeLine(rawName, MAX_NAME_CHARS)
            val hint = config.routingHints[owner]?.takeIf { it.isNotBlank() }?.let {
                sanitizeLine(it, AssistantPromptLimits.MAX_ROUTING_HINT_CHARS)
            }
            ExtensionGroup(
                owner = owner,
                kind = kind,
                displayName = displayName,
                hint = hint,
                definitions = defs.sortedBy { it.toolKey.lowercase() },
            )
        }.sortedWith(compareBy({ it.displayName.lowercase() }, { it.owner.lowercase() }))

        return buildString {
            append("<enabled_extensions_map>\n")
            if (grouped.isNotEmpty()) {
                append("Enabled extensions for this run (prefer matching specialized extensions first):\n")
                var omitted = 0
                for (group in grouped) {
                    val line = formatExtensionLine(group, catalogHidden = projection.active)
                    if (length + line.length + 220 > MAX_CAPABILITY_MAP_CHARS) {
                        omitted++
                        continue
                    }
                    append(line).append('\n')
                }
                if (omitted > 0) {
                    append("- ").append(omitted).append(" additional enabled extension(s) omitted due to map size limit.\n")
                }
                if (projection.active && projection.searchModelName != null && projection.callModelName != null) {
                    append("Catalog mode active (").append(external.size).append(" extension tools): call ")
                        .append(projection.searchModelName)
                        .append(" with a keyword or extension name to load schemas, then ")
                        .append(projection.callModelName)
                        .append(" to invoke.\n")
                }
            }
            if (builtinGroups.isNotEmpty()) {
                append("Active built-in capabilities: ").append(builtinGroups.joinToString(", ")).append('\n')
            }
            append("</enabled_extensions_map>")
        }
    }

    private fun formatExtensionLine(group: ExtensionGroup, catalogHidden: Boolean): String {
        val toolNames = group.definitions.map { def ->
            if (catalogHidden) def.toolKey.substringAfterLast('/') else def.modelName
        }
        val previewNames = toolNames.take(MAX_TOOLS_PER_EXTENSION).joinToString(", ")
        val overflow = if (toolNames.size > MAX_TOOLS_PER_EXTENSION) {
            " (+${toolNames.size - MAX_TOOLS_PER_EXTENSION} more)"
        } else ""
        val descSnippets = if (group.hint == null) {
            group.definitions
                .mapNotNull { def -> sanitizeLine(def.description, MAX_SNIPPET_CHARS).takeIf { it.isNotEmpty() } }
                .distinct()
                .take(MAX_DESC_SNIPPETS_PER_EXTENSION)
                .joinToString("; ")
        } else ""
        return buildString {
            append("- [").append(group.kind).append("] ").append(JsonPrimitive(group.displayName))
            if (group.hint != null) {
                append(" — user routing note: ").append(JsonPrimitive(group.hint))
            }
            if (previewNames.isNotEmpty()) {
                append(" | tools: ").append(previewNames).append(overflow)
            }
            if (descSnippets.isNotEmpty()) {
                append(" — ").append(JsonPrimitive(descSnippets))
            }
        }
    }

    private fun extensionKind(owner: String, defs: List<FrozenDefinition>): String = when {
        owner.startsWith("mcp/") || defs.any { it.source == Source.MCP } -> "MCP"
        owner.startsWith("script/") -> "Script"
        else -> "Plugin"
    }

    private fun defaultOwnerName(owner: String): String = when {
        owner == "script/local" -> "Local Scripts"
        owner.startsWith("script/") -> owner.removePrefix("script/")
        owner.startsWith("mcp/") -> owner.removePrefix("mcp/")
        else -> owner
    }

    private fun detectBuiltinGroups(definitions: List<FrozenDefinition>): List<String> {
        val hostKeys = definitions.asSequence()
            .filter { it.source == Source.FIRST_PARTY && !CatalogProjection.isCatalogMetaKey(it.toolKey) }
            .map { it.toolKey }
            .toSet()
        if (hostKeys.isEmpty()) return emptyList()
        val groups = mutableListOf<String>()
        if (hostKeys.any { it.startsWith("host/memory_") }) groups += "Memory"
        if (hostKeys.any { it.startsWith("host/workspace_") || it == "host/project_list" }) groups += "Workspace & Files"
        if (hostKeys.any { it.startsWith("host/terminal_") || it == "host/root_exec" }) groups += "Terminal & Shell"
        if (hostKeys.any { it.startsWith("host/web_") || it.startsWith("host/browser_") }) groups += "Web & Browser"
        if (hostKeys.any { it.startsWith("host/task_") || it == "host/session_watch" || it == "host/session_schedule" }) {
            groups += "Scheduled Tasks & Watchers"
        }
        if (hostKeys.any { it.startsWith("host/subagent_") }) groups += "Subagents"
        if (hostKeys.any { it.startsWith("host/script_") }) groups += "Script Workbench"
        if (hostKeys.any { it in UTILITY_KEYS }) groups += "Device Utilities"
        if (hostKeys.any { it.startsWith("host/screen_") && it != "host/screen_info" }) groups += "Screen Control (GUI)"
        return groups
    }

    private fun sanitizeLine(raw: String, max: Int): String {
        val clean = raw.replace(Regex("\\s+"), " ").filterNot { it.isISOControl() }.trim()
        return clean.take(if (clean.length > max && clean[max - 1].isHighSurrogate()) max - 1 else max)
    }

    private data class ExtensionGroup(
        val owner: String,
        val kind: String,
        val displayName: String,
        val hint: String?,
        val definitions: List<FrozenDefinition>,
    )

    private val UTILITY_KEYS = setOf(
        "host/clock",
        "host/device_info",
        "host/app_list",
        "host/app_search",
        "host/app_launch",
        "host/notification_send",
        "host/clipboard_read",
        "host/clipboard_write",
    )
}
