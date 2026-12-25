package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.agent.memory.CORE_BLOCK_KEYS
import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import io.github.bytejuno.thetacore.plugin.SkillDataZipBuilder
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.util.Locale

internal const val LEARNING_PROPOSE_TOOL_KEY = "host/learning_propose"

/**
 * Lets the AI submit structured memory, profile, or reusable Skill proposals into the user's
 * Learning Proposals inbox. Nothing is applied until the user explicitly reviews and approves it.
 */
internal class LearningProposalTool(
    private val store: LearningProposalStore,
    private val now: () -> Long = System::currentTimeMillis,
) : Tool {
    override val id = "learning_propose"
    override val spec = ToolSpec(
        name = id,
        description = "Submit a reusable Skill or personal Memory proposal to the user's Learning Proposals approval inbox, or list currently pending proposals. Proposals are never activated silently; the user reviews and approves or rejects them in Settings > Memory > Learning proposals. Never include passwords, API keys, tokens, or secrets.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("action") {
                    put("type", "string")
                    putJsonArray("enum") { listOf("propose_skill", "propose_memory", "propose_profile_block", "list_pending").forEach { add(it) } }
                }
                putJsonObject("slug") { put("type", "string"); put("minLength", 2); put("maxLength", 48) }
                putJsonObject("name") { put("type", "string"); put("minLength", 1); put("maxLength", 80) }
                putJsonObject("description") { put("type", "string"); put("minLength", 1); put("maxLength", 240) }
                putJsonObject("markdown") { put("type", "string"); put("minLength", 1); put("maxLength", MAX_PROPOSAL_SKILL_MARKDOWN_CHARS) }
                putJsonObject("content") { put("type", "string"); put("minLength", 1); put("maxLength", 2000) }
                putJsonObject("category") { put("type", "string"); put("minLength", 1); put("maxLength", 64) }
                putJsonObject("importance") { put("type", "integer"); put("minimum", 1); put("maximum", 5) }
                putJsonObject("pinned") { put("type", "boolean") }
                putJsonObject("block_key") {
                    put("type", "string")
                    putJsonArray("enum") { CORE_BLOCK_KEYS.forEach { add(it) } }
                }
                putJsonObject("rationale") { put("type", "string"); put("maxLength", MAX_PROPOSAL_RATIONALE_CHARS) }
            }
            putJsonArray("required") { add("action") }
        },
        risk = ToolRisk.WRITE,
        idempotent = false,
        parallelSafe = false,
        exclusiveResource = "host/learning",
        timeoutMs = 15_000,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        return try {
            val action = args.str("action")?.trim()?.lowercase(Locale.ROOT)
                ?: return fail("INVALID_ACTION", "Missing action.")
            when (action) {
                "list_pending" -> listPending()
                "propose_skill" -> proposeSkill(args, env)
                "propose_memory" -> proposeMemory(args, env)
                "propose_profile_block" -> proposeProfileBlock(args, env)
                else -> fail("INVALID_ACTION", "Unsupported action '$action'.")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (invalid: IllegalArgumentException) {
            fail("INVALID_ARGUMENT", invalid.message ?: "Invalid proposal arguments.")
        } catch (_: Exception) {
            fail("STORAGE_ERROR", "Unable to store learning proposal right now.")
        }
    }

    private suspend fun listPending(): ToolResult {
        val pending = store.read().proposals.filter { it.status == ProposalStatus.PENDING }
        val structured = buildJsonObject {
            put("count", pending.size)
            putJsonArray("proposals") {
                pending.forEach { p ->
                    addJsonObject {
                        put("id", p.id)
                        put("kind", p.kind.name)
                        put("title", p.title)
                        if (p.skillSlug.isNotEmpty()) put("skill_slug", p.skillSlug)
                        if (p.rationale.isNotEmpty()) put("rationale", p.rationale)
                        put("created_at", p.createdAt)
                    }
                }
            }
        }
        return ToolResult(
            text = if (pending.isEmpty()) "No pending learning proposals." else "${pending.size} pending learning proposal(s).",
            structured = structured,
            effect = ToolEffect.NONE,
        )
    }

    private suspend fun proposeSkill(args: JsonObject, env: ToolEnv): ToolResult {
        val rawSlug = args.str("slug")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return fail("INVALID_ARGUMENT", "slug is required for propose_skill.")
        val name = args.str("name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return fail("INVALID_ARGUMENT", "name is required for propose_skill.")
        val description = args.str("description")?.trim()?.takeIf { it.isNotEmpty() }
            ?: name
        val rawMarkdown = args.str("markdown")?.trim()?.takeIf { it.isNotEmpty() }
            ?: return fail("INVALID_ARGUMENT", "markdown is required for propose_skill.")
        val rationale = args.str("rationale")?.trim().orEmpty().take(MAX_PROPOSAL_RATIONALE_CHARS)
        if (MemoryExtractor.containsSecret(name) || MemoryExtractor.containsSecret(description) || MemoryExtractor.containsSecret(rawMarkdown)) {
            return fail("SECRET_REJECTED", "Skill proposal rejected because it appears to contain credentials or secrets.")
        }
        val slug = SkillDataZipBuilder.normalizeSkillFolder(rawSlug)
        val formatted = SkillDataZipBuilder.ensureFrontmatter(rawMarkdown, name, description)
        // Validate packaging contract upfront so approval won't fail on malformed YAML/paths.
        val pluginId = SkillDataZipBuilder.normalizePluginId("skill.learned", slug)
        SkillDataZipBuilder.buildSingleSkillZip(pluginId, name, slug, formatted, versionCode = 1L)

        val timestamp = now()
        val saved = store.enqueue(
            LearningProposal(
                kind = LearningProposalKind.SKILL_CREATE,
                title = name.take(MAX_PROPOSAL_TITLE_CHARS),
                rationale = rationale,
                skillSlug = slug,
                skillDescription = description.take(240),
                skillMarkdown = formatted.take(MAX_PROPOSAL_SKILL_MARKDOWN_CHARS),
                sourceSessionId = env.sessionId,
                automatic = env.unattended,
                createdAt = timestamp,
                updatedAt = timestamp,
            ),
        )
        return ToolResult(
            text = "Queued skill proposal '${saved.title}' for user review in Memory > Learning proposals.",
            structured = buildJsonObject {
                put("proposal_id", saved.id)
                put("kind", saved.kind.name)
                put("skill_slug", saved.skillSlug)
                put("plugin_id", pluginId)
                put("status", saved.status.name)
            },
            effect = ToolEffect.APPLIED,
        )
    }

    private suspend fun proposeMemory(args: JsonObject, env: ToolEnv): ToolResult {
        val rawContent = args.str("content")?.let(MemoryStore::normalize)?.takeIf { it.isNotBlank() }
            ?: return fail("INVALID_ARGUMENT", "content is required for propose_memory.")
        val category = args.str("category")?.trim()?.takeIf { it.isNotEmpty() } ?: "general"
        val importance = args.intVal("importance") ?: 3
        val pinned = args.boolVal("pinned") ?: false
        val rationale = args.str("rationale")?.trim().orEmpty().take(MAX_PROPOSAL_RATIONALE_CHARS)
        if (MemoryExtractor.containsSecret(rawContent) || MemoryExtractor.containsSecret(category)) {
            return fail("SECRET_REJECTED", "Memory proposal rejected because it appears to contain credentials or secrets.")
        }
        val timestamp = now()
        val saved = store.enqueue(
            LearningProposal(
                kind = LearningProposalKind.MEMORY_ADD,
                title = rawContent.take(80),
                rationale = rationale,
                content = rawContent,
                category = category,
                importance = importance,
                pinned = pinned,
                sourceSessionId = env.sessionId,
                automatic = env.unattended,
                createdAt = timestamp,
                updatedAt = timestamp,
            ),
        )
        return ToolResult(
            text = "Queued memory proposal for user review in Memory > Learning proposals.",
            structured = buildJsonObject {
                put("proposal_id", saved.id)
                put("kind", saved.kind.name)
                put("status", saved.status.name)
            },
            effect = ToolEffect.APPLIED,
        )
    }

    private suspend fun proposeProfileBlock(args: JsonObject, env: ToolEnv): ToolResult {
        val key = args.str("block_key")?.trim()?.takeIf { it in CORE_BLOCK_KEYS }
            ?: return fail("INVALID_ARGUMENT", "block_key must be one of ${CORE_BLOCK_KEYS.joinToString()}.")
        val rawContent = args.str("content")?.let(MemoryStore::normalize)
            ?: return fail("INVALID_ARGUMENT", "content is required for propose_profile_block.")
        require(rawContent.length <= 1200) { "Profile block content is limited to 1200 characters." }
        if (MemoryExtractor.containsSecret(rawContent)) {
            return fail("SECRET_REJECTED", "Profile proposal rejected because it appears to contain credentials or secrets.")
        }
        val rationale = args.str("rationale")?.trim().orEmpty().take(MAX_PROPOSAL_RATIONALE_CHARS)
        val timestamp = now()
        val saved = store.enqueue(
            LearningProposal(
                kind = LearningProposalKind.MEMORY_BLOCK,
                title = key,
                rationale = rationale,
                content = rawContent,
                blockKey = key,
                sourceSessionId = env.sessionId,
                automatic = env.unattended,
                createdAt = timestamp,
                updatedAt = timestamp,
            ),
        )
        return ToolResult(
            text = "Queued core profile update ($key) for user review in Memory > Learning proposals.",
            structured = buildJsonObject {
                put("proposal_id", saved.id)
                put("kind", saved.kind.name)
                put("block_key", key)
                put("status", saved.status.name)
            },
            effect = ToolEffect.APPLIED,
        )
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.intVal(key: String): Int? =
        (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private fun JsonObject.boolVal(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    private fun fail(code: String, message: String) = ToolResult(
        text = message,
        structured = buildJsonObject { put("code", code) },
        isError = true,
        effect = ToolEffect.NONE,
    )
}
