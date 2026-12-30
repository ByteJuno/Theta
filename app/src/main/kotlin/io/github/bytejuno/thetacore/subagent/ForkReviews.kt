package io.github.bytejuno.thetacore.subagent

import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Message
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.sdk.ToolEnv
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.*

/** Keep the exact sanitized snapshot here. Neither model input nor saved form state contains the preview. */
internal class ForkReview(
    val session: String, val run: String, prefix: List<Message>, val recipients: Map<Int, String>,
) {
    private val pairs = prefix.chunked(2)
    val turns = pairs.map { pair ->
        require(pair.size == 2 && pair.first().role == Role.USER && pair.last().role == Role.ASSISTANT)
        fun Message.text() = (parts.single() as ContentPart.Text).text
        pair.first().text() to pair.last().text()
    }
    private val token = UUID.randomUUID().toString()

    // Count the visible sanitized text once, not the original transcript or provider tokens.
    private val characterCounts = turns.map { (question, reply) ->
        question.codePointCount(0, question.length) + reply.codePointCount(0, reply.length)
    }

    fun selectedCharacters(selected: Set<Int>): Int = selected.sumOf { characterCounts[it] }

    fun confirm(selected: Set<Int>): JsonObject {
        require(selected.all { it in turns.indices })
        return buildJsonObject {
            put("receipt", token)
            put("selection", turns.indices.joinToString("") { if (it in selected) "1" else "0" })
        }
    }

    fun resolve(answer: JsonObject?): List<Message>? {
        if (answer?.get("receipt") != JsonPrimitive(token) || answer.size != 2) return null
        val mask = (answer["selection"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (mask.length != pairs.size || mask.any { it != '0' && it != '1' }) return null
        return pairs.filterIndexed { index, _ -> mask[index] == '1' }.flatten()
    }
}

internal class ForkReviews(private val prompt: () -> String) {
    private val pending = ConcurrentHashMap<String, ForkReview>()
    private val schema = Json.parseToJsonElement("""{"type":"object","properties":{
        "receipt":{"type":"string"},"selection":{"type":"string"}},"required":["receipt","selection"],
        "additionalProperties":false}""").jsonObject

    fun find(call: String, session: String, run: String) =
        pending[call]?.takeIf { it.session == session && it.run == run }

    suspend fun select(env: ToolEnv, prefix: List<Message>, recipients: Map<Int, String>): List<Message>? {
        if (env.unattended) return null
        val review = ForkReview(env.sessionId, env.runId, prefix, recipients)
        check(pending.putIfAbsent(env.callId, review) == null)
        try {
            return review.resolve(env.requestInput(prompt(), schema))
        } finally {
            pending.remove(env.callId, review)
        }
    }
}
