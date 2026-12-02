package io.github.bytejuno.thetacore.notification

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    private var enabled = initiallyEnabled
    private var disablePending = false
    private val mutableState = MutableStateFlow(NotificationAccessState())
    val state = mutableState.asStateFlow()

    @Synchronized fun refresh(): NotificationAccessState {
        val granted = try { permission() } catch (_: SecurityException) { false }
        if (!granted || !enabled) entries.clear()
        return NotificationAccessState(granted, enabled, entries.size, disablePending).also { mutableState.value = it }
    }

    @Synchronized fun setEnabled(value: Boolean) {
        // Revocation takes effect even when the preference write fails. Enabling requires a
        // successful atomic commit, so neither a failed write nor a concurrent read grants access.
        if (value && disablePending) return
        if (!value) {
            enabled = false
            disablePending = true
            entries.clear()
            refresh()
        }
        persistEnabled(value)
        disablePending = false
        enabled = value
        refresh()
    }

    @Synchronized fun clearHistory() { entries.clear(); refresh() }

    @Synchronized fun remove(key: String) { entries.remove(key); refresh() }

    @Synchronized fun record(key: String, extract: () -> RecentNotification?) {
        if (!refresh().readable) return
        if (key.length > 512) return
        // A private/ongoing update must also remove its previously public version.
        entries.remove(key)
        extract()?.let { item ->
            entries[key] = item.copy(packageName = item.packageName.take(256),
                appName = item.appName.bounded(128), title = item.title.bounded(256),
                text = item.text.bounded(2048), category = item.category?.take(64))
        }
        while (entries.size > 100) entries.remove(entries.keys.first())
        refresh()
    }

    @Synchronized fun recent(limit: Int = 20, packageName: String? = null, query: String? = null): List<RecentNotification>? {
        require(limit in 1..50)
        if (!refresh().readable) return null
        return entries.values.toList().asReversed().asSequence()
            .filter { packageName == null || it.packageName == packageName }
            .filter { query == null || it.title.contains(query, ignoreCase = true) ||
                it.text.contains(query, ignoreCase = true) || it.appName.contains(query, ignoreCase = true) }
            .take(limit).toList()
    }
}

/** Avoid splitting a UTF-16 surrogate pair when enforcing the memory/output bound. */
private fun String.bounded(limit: Int): String = take(limit).let {
    if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it
}
