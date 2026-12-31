package io.github.bytejuno.thetacore.personal

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.ZoneId

internal fun PersonalSource.titleId() = when (this) {
    PersonalSource.CONTACTS -> R.string.personal_contacts
    PersonalSource.CALLS -> R.string.personal_calls
    PersonalSource.IMAGES -> R.string.personal_images
    PersonalSource.AUDIO -> R.string.personal_audio
    PersonalSource.RECORDINGS -> R.string.personal_recordings
    PersonalSource.WECHAT_IMAGES -> R.string.personal_wechat_images
    PersonalSource.QQ_IMAGES -> R.string.personal_qq_images
    PersonalSource.FILES -> R.string.personal_files
    PersonalSource.DOWNLOADS -> R.string.personal_downloads
    PersonalSource.HISTORY -> R.string.personal_notification_history
    PersonalSource.NOTIFICATIONS -> R.string.personal_notifications
    PersonalSource.CALENDAR -> R.string.personal_calendar
}

internal fun personalReview(raw: String, strings: UiStrings): String = runCatching {
    val query = PersonalQuery.parse(Json.parseToJsonElement(raw).jsonObject)
    fun time(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toOffsetDateTime().toString()
    buildList {
        val source = strings.get(query.source.titleId())
        if (query.timeOnly) add(strings.get(R.string.personal_review_time_only, source, query.limit))
        else add(strings.get(R.string.personal_review, source, query.keyword, query.limit))
        query.owner?.let { add(strings.get(R.string.personal_owner, it)) }
        query.window.start?.let { add(strings.get(R.string.personal_after, time(it))) }
        query.window.end?.let { add(strings.get(R.string.personal_before, time(it))) }
        if (query.offset != 0) add(strings.get(R.string.personal_offset, query.offset))
        if (query.source.hasTimestamp) add(strings.get(if (query.oldestFirst) R.string.personal_oldest else R.string.personal_newest))
    }.joinToString("\n")
}.getOrDefault(raw)
