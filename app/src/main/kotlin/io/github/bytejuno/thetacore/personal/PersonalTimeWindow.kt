package io.github.bytejuno.thetacore.personal

import java.time.DateTimeException
import java.time.OffsetDateTime
import java.util.PriorityQueue

private val personalTimestamp = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(?::[0-9]{2}(?:\\.[0-9]{1,3})?)?(?:Z|[+-][0-9]{2}:[0-9]{2})")

internal fun parsePersonalTimestamp(value: String): Long {
    require(value.length in 17..29 && personalTimestamp.matches(value))
    return try {
        OffsetDateTime.parse(value).toInstant().toEpochMilli().also { require(it >= 0) }
    } catch (error: DateTimeException) {
        throw IllegalArgumentException("Invalid timestamp", error)
    }
}

internal data class PersonalTimeWindow(val start: Long? = null, val end: Long? = null) {
    init {
        require(start == null || start >= 0)
        require(end == null || end >= 0)
        require(start == null || end == null || start < end)
    }

    fun contains(stamp: Long?): Boolean {
        if (start == null && end == null) return true
        return stamp != null && stamp > 0 && (start == null || stamp >= start) && (end == null || stamp < end)
    }

    fun selection(column: String, seconds: Boolean): List<Pair<String, String>> {
        fun bound(ms: Long) = if (!seconds) ms else ms / 1000 + if (ms % 1000 == 0L) 0 else 1
        return listOfNotNull(start?.let { "$column >= ?" to bound(it).toString() },
            end?.let { "$column < ?" to bound(it).toString() })
    }
}

internal fun personalTimestampMs(value: Long, seconds: Boolean): Long? =
    value.takeIf { it > 0 && (!seconds || it <= Long.MAX_VALUE / 1000) }
        ?.let { if (seconds) it * 1000 else it }

/** Keep only the rows needed for this page where the provider cannot guarantee order. */
internal class PersonalPage(private val query: PersonalQuery) {
    private val order = compareBy<PersonalHit> { it.timeMs == null }.then(
        if (query.oldestFirst) compareBy { it.timeMs } else compareByDescending { it.timeMs }
    ).thenBy { it.record }
    private val best = PriorityQueue(order.reversed())

    fun add(hit: PersonalHit) {
        if (!query.window.contains(hit.timeMs)) return
        best.add(hit)
        if (best.size > query.offset + query.limit) best.poll()
    }

    fun results(): List<PersonalHit> = best.sortedWith(order).drop(query.offset)
}

internal fun personalTimeOrder(column: String, oldestFirst: Boolean): String {
    val direction = if (oldestFirst) "ASC" else "DESC"
    return "$column $direction, _id ASC"
}
