package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import java.time.Instant
import java.time.ZoneId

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
    val groupId: String? = null, val runningCount: Int = 0,
)

internal fun drawerSessionSections(
    sessions: List<SessionPreview>, groups: List<SessionGroup>, query: String,
    nowMillis: Long, zoneId: ZoneId,
    activeIds: Set<String> = emptySet(),
): List<DrawerSessionSection> = buildList {
    // Keep every session anchored in its own group or time bucket while running;
    // active runs float to the top inside their section instead of jumping out of their folder.
    val visible = filterDrawerSessions(sessions, query, groups)
    val folders = groups.mapTo(mutableSetOf()) { it.id }
    val byGroup = visible.groupBy { it.groupId?.takeIf(folders::contains) }
    val groupOrder = compareByDescending<SessionPreview> { it.sessionId in activeIds }
        .thenByDescending { it.pinned }
        .thenByDescending(::sessionUpdatedMillis)
    val runningFirstOrder = compareByDescending<SessionPreview> { it.sessionId in activeIds }
        .thenByDescending(::sessionUpdatedMillis)

    groups.forEach { group ->
        val rows = byGroup[group.id].orEmpty().sortedWith(groupOrder)
        if (rows.isNotEmpty()) {
            add(
                DrawerSessionSection(
                    key = "folder:${group.id}",
                    title = group.name,
                    sessions = rows,
                    groupId = group.id,
                    runningCount = rows.count { it.sessionId in activeIds },
                ),
            )
        }
    }
    val loose = byGroup[null].orEmpty()
    val pinned = loose.filter { it.pinned }.sortedWith(runningFirstOrder)
    if (pinned.isNotEmpty()) {
        add(
            DrawerSessionSection(
                key = SessionDay.PINNED,
                pinned = true,
                sessions = pinned,
                runningCount = pinned.count { it.sessionId in activeIds },
            ),
        )
    }
    bucketSessionsByTime(loose.filterNot { it.pinned }, nowMillis, zoneId).forEach { (bucket, rows) ->
        val ordered = rows.sortedWith(runningFirstOrder)
        add(
            DrawerSessionSection(
                key = bucket,
                bucket = bucket,
                sessions = ordered,
                runningCount = ordered.count { it.sessionId in activeIds },
            ),
        )
    }
}
