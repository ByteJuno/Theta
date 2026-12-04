package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.run.SessionPreview
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val SESSION_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

internal enum class SessionDay { PINNED, TODAY, YESTERDAY, EARLIER }
internal fun sessionDay(id: String, today: LocalDate, zone: ZoneId): SessionDay {
    // Chat and Entry sessions have a millisecond prefix; legacy opaque IDs stay in Earlier.
    val millis = id.substringBefore('-').toLongOrNull()?.takeIf { it >= 0 } ?: return SessionDay.EARLIER
    val date = runCatching { Instant.ofEpochMilli(millis).atZone(zone).toLocalDate() }.getOrNull()
    return when (date) { today -> SessionDay.TODAY; today.minusDays(1) -> SessionDay.YESTERDAY; else -> SessionDay.EARLIER }
}

internal fun sessionTimestampLabel(id: String, zone: ZoneId = ZoneId.systemDefault()): String? {
    val millis = id.substringBefore('-').toLongOrNull()?.takeIf { it > 0 } ?: return null
    return runCatching { Instant.ofEpochMilli(millis).atZone(zone).format(SESSION_TIME_FORMATTER) }.getOrNull()
}

internal fun sessionDisambiguationSubtitle(
    entry: SessionPreview,
    title: String,
    groupName: String?,
    duplicateTitle: Boolean,
    zone: ZoneId = ZoneId.systemDefault(),
): String? {
    val parts = mutableListOf<String>()
    if (!groupName.isNullOrBlank()) parts += groupName
    if (duplicateTitle) {
        sessionTimestampLabel(entry.sessionId, zone)?.let { parts += it }
        val snippet = entry.text?.trim()?.takeIf { it.isNotBlank() && it != title }
        if (snippet != null) parts += snippet
    } else if (entry.customTitle != null) {
        val snippet = entry.text?.trim()?.takeIf { it.isNotBlank() && it != title }
        if (snippet != null) parts += snippet
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}
internal fun groupedSessions(sessions: List<SessionPreview>, query: String,
    today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): Map<SessionDay, List<SessionPreview>> {
    val filter = query.trim()
    val visible = sessions.filter { filter.isEmpty() || it.customTitle.orEmpty().contains(filter, ignoreCase = true) || it.text.orEmpty().contains(filter, ignoreCase = true) }
    return SessionDay.entries.mapNotNull { day ->
        visible.filter { (if (it.pinned) SessionDay.PINNED else sessionDay(it.sessionId, today, zone)) == day }
            .sortedByDescending { it.sessionId }.takeIf { it.isNotEmpty() }?.let { day to it }
    }.toMap()
}
