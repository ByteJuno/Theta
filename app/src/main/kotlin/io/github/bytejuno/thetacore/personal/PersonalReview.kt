package io.github.bytejuno.thetacore.personal

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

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
    strings.get(R.string.personal_review, strings.get(query.source.titleId()), query.keyword, query.limit) +
        (query.owner?.let { "\n" + strings.get(R.string.personal_owner, it) } ?: "")
}.getOrDefault(raw)
