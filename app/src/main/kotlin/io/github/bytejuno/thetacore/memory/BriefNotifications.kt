package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.notification.NotificationHistory
import java.time.ZoneId

internal val DEFAULT_BRIEF_EXCLUSIONS = setOf(
    "android", "com.android.systemui", "com.android.providers.downloads",
    "com.google.android.inputmethod.latin", "com.sohu.inputmethod.sogouoem", "com.baidu.input",
)

private val packageSegment = Regex("[A-Za-z][A-Za-z0-9_]*")
private val separators = Regex("""[\s,，;；]+""")

internal fun validBriefExclusions(packages: Set<String>) = packages.size <= 200 && packages.all { name ->
    name.length in 1..256 && (name == "android" || ('.' in name && name.split('.').all(packageSegment::matches)))
}

internal fun parseBriefExclusions(text: String): Set<String>? =
    text.split(separators).filter(String::isNotEmpty).toSet().takeIf(::validBriefExclusions)

internal data class BriefExclusionsDraft(val text: String, val tooLong: Boolean = false) {
    val packages = if (tooLong) null else parseBriefExclusions(text)
    fun edit(input: String) = if (input.length > 52_000) copy(tooLong = true) else BriefExclusionsDraft(input)
}

// Keep the shared inbox intact. Apply exclusions before the 40-item cap and before parsing any time ranges.
internal fun BriefPolicy.notificationSignals(
    history: NotificationHistory, ownPackage: String, now: Long, zone: ZoneId,
): List<BriefSignal> {
    if (!enabled || BriefSource.NOTIFICATION !in sources) return emptyList()
    return history.recentTitles(
        limit = 40, excludedPackages = excludedNotificationPackages + ownPackage,
        fromMs = now - 86_400_000L, throughMs = now,
    ).map { notificationSignal(it, zone) }
}
