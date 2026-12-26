package io.github.bytejuno.thetacore.usage

import io.github.bytejuno.thetacore.agent.protocol.ChatRequest
import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.protocol.ModelEvent
import io.github.bytejuno.thetacore.agent.protocol.ModelExecutionMode
import io.github.bytejuno.thetacore.agent.protocol.ModelProvider
import io.github.bytejuno.thetacore.agent.protocol.TokenUsage
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Durable cross-session token usage ledger stored independently from chat histories
 * so deleting a conversation never erases historical spend or trend analytics.
 */
internal class UsageLedger(
    directory: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val zoneId: () -> ZoneId = ZoneId::systemDefault,
) {
    private val file = File(directory, "usage-ledger.json").canonicalFile
    private val lock = Any()
    private val mutableState = MutableStateFlow(readInitial())
    val state: StateFlow<UsageBook> = mutableState.asStateFlow()

    fun record(
        providerId: String,
        modelId: String,
        protocol: String,
        source: UsageSource,
        sessionId: String?,
        usage: TokenUsage,
        timestampMs: Long = now(),
    ) {
        val delta = UsageCounters(
            requests = 1L,
            inputTokens = usage.inputTokens?.coerceAtLeast(0L) ?: 0L,
            outputTokens = usage.outputTokens?.coerceAtLeast(0L) ?: 0L,
            cacheReadTokens = usage.cacheReadTokens?.coerceAtLeast(0L) ?: 0L,
            cacheWriteTokens = usage.cacheWriteTokens?.coerceAtLeast(0L) ?: 0L,
            reasoningTokens = usage.reasoningTokens?.coerceAtLeast(0L) ?: 0L,
        )
        if (delta.totalTokens == 0L && delta.cacheReadTokens == 0L && delta.cacheWriteTokens == 0L && delta.reasoningTokens == 0L) {
            return
        }
        val cleanProvider = providerId.trim().ifEmpty { "unknown" }
        val cleanModel = modelId.trim().ifEmpty { "unknown" }
        val cleanProtocol = protocol.trim().lowercase().ifEmpty { "openai-chat" }
        val zone = zoneId()
        val day = Instant.ofEpochMilli(timestampMs).atZone(zone).toLocalDate().toString()
        val cutoffDay = Instant.ofEpochMilli(timestampMs).atZone(zone).toLocalDate().minusDays(MAX_DAYS_RETAINED).toString()

        synchronized(lock) {
            val current = mutableState.value
            val bucketList = current.buckets
                .filter { it.day >= cutoffDay }
                .toMutableList()
            val matchIndex = bucketList.indexOfFirst {
                it.day == day &&
                    it.providerId == cleanProvider &&
                    it.modelId == cleanModel &&
                    it.protocol == cleanProtocol &&
                    it.source == source
            }
            if (matchIndex >= 0) {
                val existing = bucketList[matchIndex]
                bucketList[matchIndex] = existing.copy(counters = existing.counters + delta)
            } else {
                bucketList += UsageDailyBucket(
                    day = day,
                    providerId = cleanProvider,
                    modelId = cleanModel,
                    protocol = cleanProtocol,
                    source = source,
                    counters = delta,
                )
            }
            val boundedBuckets = if (bucketList.size > MAX_BUCKETS) {
                bucketList.sortedByDescending { it.day }.take(MAX_BUCKETS)
            } else bucketList

            val nextSessions = current.sessions.toMutableMap()
            if (!sessionId.isNullOrBlank()) {
                val existingSession = nextSessions[sessionId]
                val updated = if (existingSession == null) {
                    SessionUsageRecord(
                        sessionId = sessionId,
                        providerId = cleanProvider,
                        modelId = cleanModel,
                        protocol = cleanProtocol,
                        counters = delta,
                        updatedAtMs = timestampMs,
                    )
                } else {
                    existingSession.copy(
                        providerId = cleanProvider,
                        modelId = cleanModel,
                        protocol = cleanProtocol,
                        counters = existingSession.counters + delta,
                        updatedAtMs = timestampMs,
                    )
                }
                nextSessions[sessionId] = updated
            }
            val boundedSessions = if (nextSessions.size > MAX_SESSIONS) {
                nextSessions.entries
                    .sortedByDescending { it.value.updatedAtMs }
                    .take(MAX_SESSIONS)
                    .associate { it.key to it.value }
            } else nextSessions

            val nextBook = UsageBook(
                version = BOOK_VERSION,
                buckets = boundedBuckets,
                sessions = boundedSessions,
            )
            writeLocked(nextBook)
            mutableState.value = nextBook
        }
    }

    fun clearAll() = synchronized(lock) {
        val empty = UsageBook(version = BOOK_VERSION)
        writeLocked(empty)
        mutableState.value = empty
    }

    fun sessionRecord(sessionId: String): SessionUsageRecord? =
        mutableState.value.sessions[sessionId]

    fun report(
        range: UsageRange,
        pricing: UsagePricingCatalog,
        book: UsageBook = mutableState.value,
        today: LocalDate = Instant.ofEpochMilli(now()).atZone(zoneId()).toLocalDate(),
    ): UsageOverviewReport {
        val startDay = range.days?.let { today.minusDays((it - 1).toLong()) }
        val filtered = if (startDay == null) {
            book.buckets
        } else {
            val startStr = startDay.toString()
            book.buckets.filter { it.day >= startStr }
        }

        var totals = UsageCounters()
        var cacheNumerator = 0L
        var cacheDenominator = 0L
        val modelAgg = linkedMapOf<Triple<String, String, String>, UsageCounters>()
        val sourceAgg = linkedMapOf<UsageSource, UsageCounters>()
        val sourceCosts = linkedMapOf<UsageSource, MutableMap<PriceCurrency, Double>>()
        val totalCosts = linkedMapOf<PriceCurrency, Double>()
        class DayTrendAcc(
            var counters: UsageCounters = UsageCounters(),
            val costs: MutableMap<PriceCurrency, Double> = linkedMapOf(),
            var cacheNumerator: Long = 0L,
            var cacheDenominator: Long = 0L,
        )
        val trendAgg = linkedMapOf<String, DayTrendAcc>()

        for (bucket in filtered) {
            totals += bucket.counters
            val dayAcc = trendAgg.getOrPut(bucket.day) { DayTrendAcc() }
            dayAcc.counters += bucket.counters
            if (bucket.counters.cacheReadTokens > 0L) {
                cacheNumerator = cacheNumerator.saturatedPlus(bucket.counters.cacheReadTokens)
                val denom = if (bucket.protocol == "anthropic") {
                    bucket.counters.inputTokens
                        .saturatedPlus(bucket.counters.cacheReadTokens)
                        .saturatedPlus(bucket.counters.cacheWriteTokens)
                } else {
                    bucket.counters.inputTokens
                }
                cacheDenominator = cacheDenominator.saturatedPlus(denom)
                dayAcc.cacheNumerator = dayAcc.cacheNumerator.saturatedPlus(bucket.counters.cacheReadTokens)
                dayAcc.cacheDenominator = dayAcc.cacheDenominator.saturatedPlus(denom)
            }
            val modelKey = Triple(bucket.providerId, bucket.modelId, bucket.protocol)
            modelAgg[modelKey] = (modelAgg[modelKey] ?: UsageCounters()) + bucket.counters
            sourceAgg[bucket.source] = (sourceAgg[bucket.source] ?: UsageCounters()) + bucket.counters

            val resolved = pricing.resolve(bucket.providerId, bucket.modelId)
            if (resolved != null) {
                val cost = calculateUsageCost(bucket.counters, bucket.protocol, resolved.price)
                totalCosts[cost.currency] = (totalCosts[cost.currency] ?: 0.0) + cost.amount
                val sc = sourceCosts.getOrPut(bucket.source) { linkedMapOf() }
                sc[cost.currency] = (sc[cost.currency] ?: 0.0) + cost.amount
                dayAcc.costs[cost.currency] = (dayAcc.costs[cost.currency] ?: 0.0) + cost.amount
            }
        }

        val cacheHitPct = if (cacheDenominator > 0L && cacheNumerator > 0L) {
            ((cacheNumerator.toDouble() / cacheDenominator.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        } else null

        val byModel = modelAgg.entries.map { (key, counters) ->
            val (providerId, modelId, protocol) = key
            val resolved = pricing.resolve(providerId, modelId)
            val cost = resolved?.let { calculateUsageCost(counters, protocol, it.price) }
            ModelUsageRow(
                providerId = providerId,
                modelId = modelId,
                protocol = protocol,
                counters = counters,
                resolvedPrice = resolved,
                estimatedCost = cost,
            )
        }.sortedByDescending { it.counters.totalTokens }

        val bySource = sourceAgg.entries.map { (source, counters) ->
            val costs = sourceCosts[source].orEmpty()
                .entries
                .sortedBy { it.key.ordinal }
                .map { CurrencyAmount(it.key, it.value) }
            SourceUsageRow(source = source, counters = counters, costs = costs)
        }.sortedByDescending { it.counters.totalTokens }

        fun toTrendPoint(day: String, acc: DayTrendAcc?): DailyTrendPoint {
            if (acc == null) return DailyTrendPoint(day, 0L, 0L, UsageCounters(), emptyList(), null)
            val costs = acc.costs.entries.sortedBy { it.key.ordinal }.map { CurrencyAmount(it.key, it.value) }
            val hitPct = if (acc.cacheDenominator > 0L && acc.cacheNumerator > 0L) {
                ((acc.cacheNumerator.toDouble() / acc.cacheDenominator.toDouble()) * 100.0).toInt().coerceIn(0, 100)
            } else null
            return DailyTrendPoint(
                day = day,
                totalTokens = acc.counters.totalTokens,
                requests = acc.counters.requests,
                counters = acc.counters,
                costs = costs,
                cacheHitPercent = hitPct,
            )
        }

        val trend = when (range) {
            UsageRange.DAYS_7, UsageRange.DAYS_30 -> {
                val days = range.days!!
                (days - 1 downTo 0).map { offset ->
                    val d = today.minusDays(offset.toLong()).toString()
                    toTrendPoint(d, trendAgg[d])
                }
            }
            UsageRange.TODAY -> {
                val d = today.toString()
                listOf(toTrendPoint(d, trendAgg[d]))
            }
            UsageRange.ALL -> trendAgg.entries
                .sortedBy { it.key }
                .takeLast(90)
                .map { toTrendPoint(it.key, it.value) }
        }

        val costsByCurrency = totalCosts.entries
            .sortedBy { it.key.ordinal }
            .map { CurrencyAmount(it.key, it.value) }
        val unpricedModelCount = byModel.count { it.resolvedPrice == null }

        return UsageOverviewReport(
            range = range,
            totals = totals,
            cacheHitPercent = cacheHitPct,
            costsByCurrency = costsByCurrency,
            unpricedModelCount = unpricedModelCount,
            trend = trend,
            byModel = byModel,
            bySource = bySource,
        )
    }

    private fun readInitial(): UsageBook = synchronized(lock) {
        if (!file.exists()) return UsageBook(version = BOOK_VERSION)
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.size > MAX_BOOK_BYTES) return UsageBook(version = BOOK_VERSION)
            val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            if ((root["version"]?.jsonPrimitive?.intOrNull ?: 0) != BOOK_VERSION) {
                return UsageBook(version = BOOK_VERSION)
            }
            val buckets = root["buckets"]?.jsonArray.orEmpty().mapNotNull { el ->
                runCatching { decodeBucket(el.jsonObject) }.getOrNull()
            }
            val sessions = root["sessions"]?.jsonObject?.entries?.mapNotNull { (id, el) ->
                runCatching { id to decodeSession(id, el.jsonObject) }.getOrNull()
            }?.toMap().orEmpty()
            UsageBook(version = BOOK_VERSION, buckets = buckets, sessions = sessions)
        }.getOrElse { UsageBook(version = BOOK_VERSION) }
    }

    private fun writeLocked(book: UsageBook) {
        val payload = buildJsonObject {
            put("version", BOOK_VERSION)
            put("buckets", buildJsonArray {
                book.buckets.forEach { add(encodeBucket(it)) }
            })
            put("sessions", buildJsonObject {
                book.sessions.forEach { (id, record) ->
                    put(id, encodeSession(record))
                }
            })
        }
        UsagePricingCatalog.atomicWrite(file, payload.toString().toByteArray(Charsets.UTF_8))
    }

    private fun encodeBucket(b: UsageDailyBucket): JsonObject = buildJsonObject {
        put("day", b.day)
        put("providerId", b.providerId)
        put("modelId", b.modelId)
        put("protocol", b.protocol)
        put("source", b.source.name)
        put("counters", encodeCounters(b.counters))
    }

    private fun decodeBucket(obj: JsonObject): UsageDailyBucket = UsageDailyBucket(
        day = obj["day"]!!.jsonPrimitive.content,
        providerId = obj["providerId"]!!.jsonPrimitive.content,
        modelId = obj["modelId"]!!.jsonPrimitive.content,
        protocol = obj["protocol"]?.jsonPrimitive?.contentOrNull.orEmpty().ifEmpty { "openai-chat" },
        source = obj["source"]?.jsonPrimitive?.contentOrNull?.let { UsageSource.valueOf(it) } ?: UsageSource.CHAT,
        counters = decodeCounters(obj["counters"]!!.jsonObject),
    )

    private fun encodeSession(s: SessionUsageRecord): JsonObject = buildJsonObject {
        put("providerId", s.providerId)
        put("modelId", s.modelId)
        put("protocol", s.protocol)
        put("updatedAtMs", s.updatedAtMs)
        put("counters", encodeCounters(s.counters))
    }

    private fun decodeSession(sessionId: String, obj: JsonObject): SessionUsageRecord = SessionUsageRecord(
        sessionId = sessionId,
        providerId = obj["providerId"]?.jsonPrimitive?.contentOrNull.orEmpty().ifEmpty { "unknown" },
        modelId = obj["modelId"]?.jsonPrimitive?.contentOrNull.orEmpty().ifEmpty { "unknown" },
        protocol = obj["protocol"]?.jsonPrimitive?.contentOrNull.orEmpty().ifEmpty { "openai-chat" },
        counters = decodeCounters(obj["counters"]!!.jsonObject),
        updatedAtMs = obj["updatedAtMs"]?.jsonPrimitive?.longOrNull ?: 0L,
    )

    private fun encodeCounters(c: UsageCounters): JsonObject = buildJsonObject {
        put("r", c.requests)
        put("in", c.inputTokens)
        put("out", c.outputTokens)
        if (c.cacheReadTokens > 0L) put("cr", c.cacheReadTokens)
        if (c.cacheWriteTokens > 0L) put("cw", c.cacheWriteTokens)
        if (c.reasoningTokens > 0L) put("rs", c.reasoningTokens)
    }

    private fun decodeCounters(obj: JsonObject): UsageCounters = UsageCounters(
        requests = obj["r"]?.jsonPrimitive?.longOrNull ?: 0L,
        inputTokens = obj["in"]?.jsonPrimitive?.longOrNull ?: 0L,
        outputTokens = obj["out"]?.jsonPrimitive?.longOrNull ?: 0L,
        cacheReadTokens = obj["cr"]?.jsonPrimitive?.longOrNull ?: 0L,
        cacheWriteTokens = obj["cw"]?.jsonPrimitive?.longOrNull ?: 0L,
        reasoningTokens = obj["rs"]?.jsonPrimitive?.longOrNull ?: 0L,
    )

    private companion object {
        const val BOOK_VERSION = 1
        const val MAX_DAYS_RETAINED = 365L
        const val MAX_BUCKETS = 5_000
        const val MAX_SESSIONS = 500
        const val MAX_BOOK_BYTES = 4_000_000
    }
}

/**
 * Wraps a [ModelTarget] so the latest [ModelEvent.Usage] reported on each provider call
 * is recorded into [ledger] exactly once when the stream ends or cancels.
 */
internal fun ModelTarget.recordingUsage(
    ledger: UsageLedger,
    providerId: String,
    modelId: String,
    protocol: String,
    source: UsageSource,
    sessionId: String? = null,
): ModelTarget {
    val delegate = this.provider
    val wrapped = object : ModelProvider by delegate {
        override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
            var latestUsage: TokenUsage? = null
            try {
                delegate.chat(request, auth).collect { event ->
                    if (event is ModelEvent.Usage) latestUsage = event.usage
                    emit(event)
                }
            } finally {
                latestUsage?.let { usage ->
                    runCatching {
                        ledger.record(
                            providerId = providerId,
                            modelId = request.model.ifBlank { modelId },
                            protocol = protocol,
                            source = source,
                            sessionId = sessionId,
                            usage = usage,
                        )
                    }
                }
            }
        }
    }
    return ModelTarget(id, wrapped, credentials)
}
