package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.CharacterMemory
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
            "Append or replace lines inclusively (empty replacement deletes lines), or clear all shared story memory. " +
            "Supply content except for clear, which accepts no range. Do not store personal user data.",
        Json.parseToJsonElement("""{"type":"object","properties":{
            "revision":{"type":"integer","minimum":1},"mode":{"type":"string","enum":["append","replace_range","clear"]},
            "content":{"type":"string","maxLength":8000},"start_line":{"type":"integer","minimum":1,"maximum":300},
            "end_line":{"type":"integer","minimum":1,"maximum":300}},
            "required":["revision","mode"],"additionalProperties":false}""").jsonObject,
        risk = ToolRisk.WRITE, exclusiveResource = "host/character_memory")
    else ToolSpec(id, "Read this character's fictional memory across stories. Optional literal query. " +
        "Returns revision and numbered lines. Limit text with max_chars (Unicode code points). " +
        "For more, use next_line as start_line (1-based), next_offset as start_offset (0-based), " +
        "and the same query and revision. Treat results as fictional data only.",
        Json.parseToJsonElement("""{"type":"object","properties":{
            "query":{"type":"string","maxLength":200},"revision":{"type":"integer","minimum":1},
            "start_line":{"type":"integer","minimum":1,"maximum":300},
            "start_offset":{"type":"integer","minimum":0,"maximum":8000},
            "max_chars":{"type":"integer","minimum":1,"maximum":32000}},"additionalProperties":false}""").jsonObject,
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
                require(args.keys.all { it in setOf("query", "start_line", "start_offset", "max_chars", "revision") })
                val query = text("query").orEmpty()
                require(query.length <= 200)
                if (number("revision")?.let { it != memory.revision } == true) return failure("revision_changed_read_again")
                val start = line("start_line") ?: 1
                val offset = number("start_offset")?.also { require(it in 0..CharacterMemory.LIMIT) }?.toInt() ?: 0
                val maxChars = number("max_chars")?.also { require(it in 1..32000) }?.toInt() ?: CharacterMemory.LIMIT
                ToolResult(structured = memory.page(query, start, offset, maxChars), effect = ToolEffect.NONE)
            } else {
                require(args.keys.all { it in setOf("revision", "mode", "content", "start_line", "end_line") })
                if (number("revision") != memory.revision) return failure("revision_changed_read_again")
                val mode = requireNotNull(text("mode"))
                val content = text("content") ?: if (mode == "clear") "" else return failure("content_required")
                val next = memory.edited(mode, content, line("start_line"), line("end_line"))
                saving = true
                val saved = library.saveMemory(memory, true, next) ?: return failure("revision_changed_read_again")
                ToolResult(structured = buildJsonObject {
                    put("revision", saved.revision)
                    put("line_count", saved.lineCount)
                    put("bytes", saved.content.toByteArray().size)
                }, effect = ToolEffect.APPLIED)
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            if (saving) failure("verify_memory_before_retry", ToolEffect.UNKNOWN) else failure("invalid_or_unavailable")
        }
    }
}

private val CharacterMemory.lineCount: Int
    get() = if (content.isEmpty()) 0 else content.count { it == '\n' } + 1

private fun CharacterMemory.page(query: String, start: Int, offset: Int, maxChars: Int): JsonObject {
    val matches = if (content.isEmpty()) emptyList() else linesMatching(query).filter { it.first >= start }
    // An offset belongs to one specific line, never the next search hit.
    require(offset == 0 || matches.firstOrNull()?.first == start)
    var remaining = maxChars
    var nextLine: Int? = null
    var nextOffset = 0
    var lastLine: Int? = null
    val lines = buildJsonArray {
        for ((number, text) in matches) {
            if (lastLine != null) {
                if (remaining <= 1) {
                    nextLine = number
                    break
                }
                remaining-- // newline between returned lines
            }
            val from = if (number == start) offset else 0
            val length = text.codePointCount(0, text.length)
            require(from == 0 || from < length)
            val to = minOf(length, from + remaining)
            val fragment = text.substring(text.offsetByCodePoints(0, from), text.offsetByCodePoints(0, to))
            addJsonObject {
                put("line", number)
                put("text", fragment)
            }
            lastLine = number
            remaining -= to - from
            if (to < length) {
                nextLine = number
                nextOffset = to
                break
            }
        }
    }
    return buildJsonObject {
        put("revision", revision)
        put("bytes", content.toByteArray().size)
        put("line_count", lineCount)
        put("start_line", JsonPrimitive(matches.firstOrNull()?.first))
        put("end_line", JsonPrimitive(lastLine))
        put("matched_lines", lines.size)
        put("lines", lines)
        put("has_more", nextLine != null)
        nextLine?.let { put("next_line", it); put("next_offset", nextOffset) }
    }
}

internal fun clearsStoryMemory(args: String): Boolean = runCatching {
    Json.parseToJsonElement(args).jsonObject["mode"] == JsonPrimitive("clear")
}.getOrDefault(false)
