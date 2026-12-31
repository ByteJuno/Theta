package io.github.bytejuno.thetacore.notification

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArraySet

internal data class RecentNotification(
    val packageName: String, val appName: String, val title: String, val text: String,
    val postedAtEpochMs: Long, val category: String?,
)

internal data class NotificationAccessState(val granted: Boolean = false, val enabled: Boolean = false,
    val count: Int = 0, val disablePending: Boolean = false) {
    val readable get() = granted && enabled
}

/** All admission, reads and revocation share one monitor. Content is never written to disk. */
internal class NotificationHistory(
    private val permission: () -> Boolean,
    initiallyEnabled: Boolean = false,
    private val persistEnabled: (Boolean) -> Unit = {},
) {
    private val entries = LinkedHashMap<String, RecentNotification>()
    // Keys only. The two views share the original 100-entry bound and revocation lifecycle.
    private val dismissed = mutableSetOf<String>()
    private val eligible = mutableSetOf<String>()
    private var enabled = initiallyEnabled
    private var retainDismissed = false

    private var disablePending = false
    private val mutableState = MutableStateFlow(NotificationAccessState())
    val state = mutableState.asStateFlow()
    private val listeners = CopyOnWriteArraySet<(RecentNotification) -> Unit>()

    @Synchronized fun retainDismissed(value: Boolean) {
        if (!value) {
            dismissed.forEach(entries::remove)
            dismissed.clear()
            eligible.clear()
        }
        retainDismissed = value
        refresh()
    }

    @Synchronized fun dismiss(key: String) {
        if (!refresh().readable) return
        if (retainDismissed && key in eligible && key in entries) dismissed.add(key)
        else remove(key)
    }

    private fun wipe() {
        entries.clear()
        dismissed.clear()
        eligible.clear()
    }

    fun addListener(listener: (RecentNotification) -> Unit) { listeners.add(listener) }
    fun removeListener(listener: (RecentNotification) -> Unit) { listeners.remove(listener) }

    @Synchronized fun refresh(): NotificationAccessState {
        val granted = try { permission() } catch (_: SecurityException) { false }
        if (!granted || !enabled) wipe()
        return NotificationAccessState(granted, enabled, entries.size, disablePending).also { mutableState.value = it }
    }

    @Synchronized fun setEnabled(value: Boolean) {
        // Revocation takes effect even when the preference write fails. Enabling requires a
        // successful atomic commit, so neither a failed write nor a concurrent read grants access.
        if (value && disablePending) return
        if (!value) {
            enabled = false
            disablePending = true
            wipe()
            refresh()
        }
        persistEnabled(value)
        disablePending = false
        enabled = value
        refresh()
    }

    @Synchronized fun clearHistory() { wipe(); refresh() }

    @Synchronized fun remove(key: String) { discard(key); refresh() }

    private fun discard(key: String) {
        entries.remove(key)
        dismissed.remove(key)
        eligible.remove(key)
    }

    fun record(key: String, extract: () -> RecentNotification?) {
        val recorded = recordLocked(key, extract) ?: return
        listeners.forEach { listener -> runCatching { listener(recorded) } }
    }

    @Synchronized private fun recordLocked(key: String, extract: () -> RecentNotification?): RecentNotification? {
        if (!refresh().readable) return null
        if (key.length > 512) return null
        // A private/ongoing update must also remove its previously public version.
        discard(key)
        var sanitized: RecentNotification? = null
        extract()?.let { item ->
            sanitized = item.copy(packageName = item.packageName.take(256),
                appName = item.appName.bounded(128), title = item.title.bounded(256),
                text = item.text.bounded(2048), category = item.category?.take(64))
            entries[key] = sanitized!!
            if (retainDismissed) eligible.add(key)
        }
        while (entries.size > 100) discard(entries.keys.first())
        refresh()
        return sanitized
    }

    /** Active title-only view. Excluded apps and repeated updates must not consume the limit. */
    @Synchronized fun recentTitles(
        limit: Int, excludedPackages: Set<String>, fromMs: Long, throughMs: Long,
    ): List<RecentNotification> {
        require(limit in 1..50)
        if (!refresh().readable) return emptyList()
        return entries.toList().asReversed().asSequence()
            .filter { (key, item) -> key !in dismissed && item.postedAtEpochMs in fromMs..throughMs &&
                item.packageName.isNotBlank() && item.packageName !in excludedPackages && item.title.isNotBlank() }
            .map { it.second }
            .sortedByDescending { it.postedAtEpochMs }
            .distinctBy { it.packageName to it.title }
            .take(limit)
            .map { it.copy(text = "") }
            .toList()
    }

    @Synchronized fun recent(
        limit: Int = 20, packageName: String? = null, query: String? = null,
        includeDismissed: Boolean = false, now: Long = System.currentTimeMillis(),
        fromMs: Long? = null, untilMs: Long? = null, offset: Int = 0, oldestFirst: Boolean? = null,
    ): List<RecentNotification>? {
        require(limit in 1..50 && offset in 0..100)
        if (!refresh().readable) return null
        if (includeDismissed && !retainDismissed) return null
        val candidates = entries.toList().asReversed().asSequence()
            .filter { (key, item) ->
                if (includeDismissed) key in eligible && item.postedAtEpochMs in (now - 7L * 86_400_000)..now
                else key !in dismissed
            }.map { it.second }
            .filter { packageName == null || it.packageName == packageName }
            .filter { query == null || it.title.contains(query, ignoreCase = true) ||
                it.text.contains(query, ignoreCase = true) || it.appName.contains(query, ignoreCase = true) }
            .filter { (fromMs == null || it.postedAtEpochMs >= fromMs) &&
                (untilMs == null || it.postedAtEpochMs < untilMs) }
        val sorted = when (oldestFirst) {
            null -> candidates
            true -> candidates.sortedBy { it.postedAtEpochMs }
            false -> candidates.sortedByDescending { it.postedAtEpochMs }
        }
        return sorted.drop(offset).take(limit).toList()
    }
}

/** Avoid splitting a UTF-16 surrogate pair when enforcing the memory/output bound. */
private fun String.bounded(limit: Int): String = take(limit).let {
    if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it
}
