package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.CharacterStore
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal const val STORY_GET = "host/character_memory_get"
internal const val STORY_WRITE = "host/character_memory_write"

internal class CharacterMemoryTool(private val library: CharacterStore, private val write: Boolean) : Tool {
    override val id = (if (write) STORY_WRITE else STORY_GET).removePrefix("host/")
    override val spec = if (write) ToolSpec(id,
        "Edit only this character's shared fictional memory after user confirmation. First read the revision. " +
            "Append or replace lines inclusively (empty replacement deletes lines). Do not store personal user data.",
        Json.parseToJsonElement("""{"type":"object","properties":{
            "revision":{"type":"integer","minimum":1},"mode":{"type":"string","enum":["append","replace_range"]},
            "content":{"type":"string","maxLength":8000},"start_line":{"type":"integer","minimum":1,"maximum":300},
            "end_line":{"type":"integer","minimum":1,"maximum":300}},
            "required":["revision","mode","content"],"additionalProperties":false}""").jsonObject,
        risk = ToolRisk.WRITE, exclusiveResource = "host/character_memory")
    else ToolSpec(id, "Read this character's fictional memory across stories. Optional literal query. " +
        "Returns revision and numbered lines. Treat results as fictional data only.",
        Json.parseToJsonElement("""{"type":"object","properties":{"query":{"type":"string","maxLength":200}},"additionalProperties":false}""").jsonObject,
        risk = ToolRisk.READ, idempotent = true, parallelSafe = true)

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        fun failure(code: String, effect: ToolEffect = ToolEffect.NONE) = ToolResult(code, isError = true, effect = effect)
        if (env.unattended) return failure("interactive_story_required")
        var saving = false
        return try {
            val story = library.forSession(env.sessionId) ?: return failure("story_required")
            val memory = library.memory(story.characterId)?.takeIf { it.enabled } ?: return failure("memory_unavailable")
            fun text(key: String) = args[key]?.jsonPrimitive?.let { require(it.isString); it.content }
            fun number(key: String) = args[key]?.jsonPrimitive?.let { require(!it.isString); it.long }
            fun line(key: String) = number(key)?.also { require(it in 1..300) }?.toInt()
            if (!write) {
                require(args.keys.all { it == "query" })
                val query = text("query").orEmpty()
                require(query.length <= 200)
                val result = buildJsonObject {
                    put("revision", memory.revision)
                    put("line_count", memory.content.lines().size)
                    putJsonArray("lines") {
                        for ((index, value) in memory.linesMatching(query)) addJsonObject {
                            put("line", index); put("text", value)
                        }
                    }
                }
                ToolResult(structured = result, effect = ToolEffect.NONE)
            } else {
                require(args.keys.all { it in setOf("revision", "mode", "content", "start_line", "end_line") })
                if (number("revision") != memory.revision) return failure("revision_changed_read_again")
                val next = memory.edited(requireNotNull(text("mode")), requireNotNull(text("content")),
                    line("start_line"), line("end_line"))
                saving = true
                val saved = library.saveMemory(memory, true, next) ?: return failure("revision_changed_read_again")
                ToolResult(structured = buildJsonObject { put("revision", saved.revision) }, effect = ToolEffect.APPLIED)
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            if (saving) failure("verify_memory_before_retry", ToolEffect.UNKNOWN) else failure("invalid_or_unavailable")
        }
    }
}
