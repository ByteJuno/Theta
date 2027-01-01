package io.github.bytejuno.thetacore.memory

import kotlinx.serialization.json.*

internal const val DEFAULT_BRIEF_INPUT_LIMIT = 120_000
internal val briefInputLimits = 1_000..1_000_000

/** No prompt, provider, topic, or note identifier is needed to enforce a rolling allowance. */
internal data class BriefInput(val time: Long, val tokens: Int, val estimated: Boolean) {
    init { require(time >= 0 && tokens > 0) }
    fun json() = buildJsonObject {
        put("time", time); put("tokens", tokens); put("estimated", estimated)
    }

    companion object {
        fun decode(item: JsonObject) = BriefInput(item.getValue("time").jsonPrimitive.long,
            item.getValue("tokens").jsonPrimitive.int, item.getValue("estimated").jsonPrimitive.boolean)
    }
}

// Include future timestamps after a clock rollback. The three-hour cooldown bounds the list.
internal fun BriefBook.recentInputs(now: Long) = inputs.filter { it.time > now - 86_400_000L }

internal fun BriefBook.reserveInput(now: Long, prompt: String): BriefBook? {
    val recent = recentInputs(now)
    // Conservative preflight for different tokenizers. The provider may still report more.
    val estimate = prompt.encodeToByteArray().size
    if (recent.sumOf { it.tokens.toLong() } + estimate > policy.inputLimit) return null
    return copy(inputs = recent + BriefInput(now, estimate, estimated = true))
}

/** Streaming providers can repeat cumulative input counts. Only reconcile the current request. */
internal class BriefInputReceipt {
    private var reported = 0
    fun reportInputTokens(tokens: Long) {
        reported = maxOf(reported, tokens.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
    }
    fun settle(book: BriefBook): BriefBook {
        if (reported == 0) return book
        val last = book.inputs.last()
        return book.copy(inputs = book.inputs.dropLast(1) + last.copy(tokens = reported, estimated = false))
    }
}
