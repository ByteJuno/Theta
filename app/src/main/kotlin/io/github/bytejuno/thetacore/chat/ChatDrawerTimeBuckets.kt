package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import java.time.Instant
import java.time.ZoneId

private enum class ActiveSectionKey { RUNS }

internal enum class DrawerTimeBucket { TODAY, RECENT, EARLIER }

internal fun sessionUpdatedMillis(session: SessionPreview): Long = session.updatedAtMillis
    ?: session.sessionId.substringBefore('-').toLongOrNull()?.takeIf { it >= 0 }
    ?: Long.MIN_VALUE

/** Calendar days in the supplied zone; equal timestamps retain input order. */
internal fun bucketSessionsByTime(
    sessions: List<SessionPreview>,
    nowMillis: Long,
    zoneId: ZoneId,
): Map<DrawerTimeBucket, List<SessionPreview>> {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
    val start = today.atStartOfDay(zoneId).toInstant().toEpochMilli()
    val recent = today.minusDays(6).atStartOfDay(zoneId).toInstant().toEpochMilli()
    val grouped = sessions.sortedByDescending(::sessionUpdatedMillis).groupBy {
        when {
            sessionUpdatedMillis(it) >= start -> DrawerTimeBucket.TODAY
            sessionUpdatedMillis(it) >= recent -> DrawerTimeBucket.RECENT
            else -> DrawerTimeBucket.EARLIER
        }
    }
    return DrawerTimeBucket.entries.mapNotNull { bucket -> grouped[bucket]?.let { bucket to it } }.toMap()
}

internal fun filterDrawerSessions(
    sessions: List<SessionPreview>, query: String, groups: List<SessionGroup>,
): List<SessionPreview> {
    val filter = query.trim()
    val names = groups.associate { it.id to it.name }
    return sessions.filter {
        filter.isEmpty() || it.title.orEmpty().contains(filter, true) ||
            it.text.orEmpty().contains(filter, true) || names[it.groupId].orEmpty().contains(filter, true)
    }
}

internal data class DrawerSessionSection(
    val key: Any, val title: String? = null, val bucket: DrawerTimeBucket? = null,
    val pinned: Boolean = false, val sessions: List<SessionPreview>, val active: Boolean = false,
    val groupId: String? = null,
)

internal fun drawerSessionSections(
    sessions: List<SessionPreview>, groups: List<SessionGroup>, query: String,
    nowMillis: Long, zoneId: ZoneId,
    activeIds: Set<String> = emptySet(),
): List<DrawerSessionSection> = buildList {
    // Only promote matching rows. Their group/pin metadata stays intact when a run ends.
    val (running, visible) = filterDrawerSessions(sessions, query, groups).partition { it.sessionId in activeIds }
    if (running.isNotEmpty()) add(DrawerSessionSection(ActiveSectionKey.RUNS,
        sessions = running.sortedByDescending(::sessionUpdatedMillis), active = true))
    val folders = groups.mapTo(mutableSetOf()) { it.id }
    val byGroup = visible.groupBy { it.groupId?.takeIf(folders::contains) }
    groups.forEach { group ->
        val rows = byGroup[group.id].orEmpty()
            .sortedByDescending(::sessionUpdatedMillis).sortedByDescending { it.pinned }
        if (rows.isNotEmpty()) add(DrawerSessionSection("folder:${group.id}", title = group.name, sessions = rows, groupId = group.id))
    }
    val loose = byGroup[null].orEmpty()
    val pinned = loose.filter { it.pinned }.sortedByDescending(::sessionUpdatedMillis)
    if (pinned.isNotEmpty()) add(DrawerSessionSection(SessionDay.PINNED, pinned = true, sessions = pinned))
    bucketSessionsByTime(loose.filterNot { it.pinned }, nowMillis, zoneId).forEach { (bucket, rows) ->
        add(DrawerSessionSection(bucket, bucket = bucket, sessions = rows))
    }
}
