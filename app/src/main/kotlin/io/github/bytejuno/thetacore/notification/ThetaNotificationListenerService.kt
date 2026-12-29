package io.github.bytejuno.thetacore.notification

import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Future events only: connecting or opting in never imports earlier active notifications. */
class ThetaNotificationListenerService : NotificationListenerService() {
    private val history get() = NotificationRuntime.history(this)
    override fun onListenerConnected() { history.refresh() }
    override fun onListenerDisconnected() { history.clearHistory() }
    override fun onDestroy() { history.clearHistory(); super.onDestroy() }

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap) {
        history.record(sbn.key) {
            val ranking = Ranking()
            if (rankingMap.getRanking(sbn.key, ranking) &&
                ranking.lockscreenVisibilityOverride == Notification.VISIBILITY_SECRET) null
            else extractRecentNotification(this, sbn)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) { history.remove(sbn.key) }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        // Only explicit swipes can enter the opted-in history. App cancellations and policy removals purge.
        if (reason == REASON_CANCEL || reason == REASON_CANCEL_ALL) history.dismiss(sbn.key)
        else history.remove(sbn.key)
    }

    override fun onNotificationRankingUpdate(rankingMap: RankingMap) {
        val ranking = Ranking()
        rankingMap.orderedKeys.forEach { key ->
            if (rankingMap.getRanking(key, ranking) &&
                ranking.lockscreenVisibilityOverride == Notification.VISIBILITY_SECRET) history.remove(key)
        }
        history.refresh()
    }
}

/** Read only literal title/body, never remote views, actions, intents, URIs or message history. */
internal fun extractRecentNotification(context: Context, sbn: StatusBarNotification): RecentNotification? {
    val n = sbn.notification
    if (sbn.packageName == context.packageName || n.visibility == Notification.VISIBILITY_SECRET ||
        n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0 ||
        n.category in setOf(Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_CALL)) return null
    return try {
        val extras = n.extras
        if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return null
        // Public SDKs through API 37 do not expose Ranking.hasSensitiveContent (SystemApi).
        // Honor supplied platform/vendor markers without reflection or hidden-API bypasses.
        if (extras.keySet().any { key ->
            (key.contains("sensitive", true) || key.contains("redact", true)) &&
                @Suppress("DEPRECATION") (extras.get(key) != false)
        }) return null
        val title = extras.getCharSequence(Notification.EXTRA_TITLE) ?: ""
        val expandedTitle = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)
        val text = extras.getCharSequence(Notification.EXTRA_TEXT) ?: ""
        val expanded = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
        if (title.length > 4096 || (expandedTitle?.length ?: 0) > 4096 ||
            text.length > 16_384 || (expanded?.length ?: 0) > 16_384) return null
        // The only sensitivity marker may be in either version of the notification.
        if (sensitiveNotificationText.containsMatchIn(title) || sensitiveNotificationText.containsMatchIn(text) ||
            (expandedTitle != null && sensitiveNotificationText.containsMatchIn(expandedTitle)) ||
            (expanded != null && sensitiveNotificationText.containsMatchIn(expanded))) return null
        val titleText = title.toString()
        val bodyText = (expanded ?: text).toString()
        if (titleText.isBlank() && bodyText.isBlank()) return null
        val label = try {
            context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(sbn.packageName, 0))
                .take(128).toString()
        } catch (_: PackageManager.NameNotFoundException) { sbn.packageName }
        RecentNotification(sbn.packageName, label, titleText, bodyText, sbn.postTime, n.category)
    } catch (_: RuntimeException) {
        // Malformed extras are untrusted. Never log their content or exception message.
        null
    }
}

// Conservative defense in depth; this is not a claim that every OTP can be recognized.
private val sensitiveNotificationText = Regex(
    "(?i)\\b(?:otp|one[ -]?time|verification|authentication|password|passcode|security code|content hidden|sensitive notification)\\b|" +
        "验证码|驗證碼|动态码|動態碼|校验码|密[码碼]|通知内容已隐藏|敏感通知|(?<![0-9])[0-9]{4,8}(?![0-9])",
)
