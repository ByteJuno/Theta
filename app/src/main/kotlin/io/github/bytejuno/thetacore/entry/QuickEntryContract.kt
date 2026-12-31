package io.github.bytejuno.thetacore.entry

import android.content.Context
import android.content.Intent

/** Version 1 is a UI-only wakeup contract; it never carries a tool command or session ID. */
object QuickEntryContract {
    const val ACTION_QUICK_ASK = "io.github.bytejuno.thetacore.action.QUICK_ASK"
    const val EXTRA_INITIAL_TEXT = "io.github.bytejuno.thetacore.extra.INITIAL_TEXT"
    const val EXTRA_AUTO_SEND = "io.github.bytejuno.thetacore.extra.AUTO_SEND"
    const val EXTRA_AUTO_START_VOICE = "io.github.bytejuno.thetacore.extra.AUTO_START_VOICE"
    internal const val EXTRA_ATTACH_SCREENSHOT = "io.github.bytejuno.thetacore.extra.ATTACH_SCREENSHOT"
    internal const val SAVED_SHORTCUT_CONSUMED = "shortcut_consumed"
    internal const val SAVED_SHARE_CONSUMED = "share_consumed"
    internal const val SAVED_ENTRY_MESSAGE = "entry_message"
    internal const val SAVED_ENTRY_SESSION = "entry_session"
    internal const val SAVED_ENTRY_TEMPORARY = "entry_temporary"
    internal const val SAVED_SHARE_EXPANDED_PENDING = "share_expanded_pending"
    internal const val SAVED_SHARE_RETRY = "share_retry"
    internal const val SAVED_ASSISTANT_SESSION = "assistant_session"
    internal const val SAVED_SHARE_REQUEST_ID = "share_request_id"
    internal const val SAVED_CAPTURE_CONSUMED = "shortcut_capture_consumed"
    internal const val ACTION_INTERNAL = "io.github.bytejuno.thetacore.action.INTERNAL_QUICK_ASK"
    internal const val ACTION_FULL_CHAT = "io.github.bytejuno.thetacore.action.FULL_CHAT"
    internal const val START_NEW = "io.github.bytejuno.thetacore.entry.START_NEW"
    internal const val SAVED_FULL_CHAT_REQUEST = "full_chat_request"
    internal const val PENDING_SHARE = "io.github.bytejuno.thetacore.entry.PENDING_SHARE"
    internal const val CAPTURE_PROVIDER = "quick-screen"
    internal const val CAPTURE_TOOL = "host/screen_capture"

    internal fun internalIntent(context: Context) = Intent(context, QuickAskActivity::class.java).setAction(ACTION_INTERNAL)

    internal fun shortcutIntent(context: Context, prompt: String? = null, attachScreenshot: Boolean = false) =
        internalIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_INITIAL_TEXT, prompt?.take(QuickWorkflowPresets.MAX_PROMPT))
            .putExtra(EXTRA_ATTACH_SCREENSHOT, attachScreenshot)

    // Dedicated screenshot workflows and shares need the translucent review surface.
    // A generic public wakeup is UI-only. It never forwards automation extras.
    internal fun followsWakeupDestination(intent: Intent): Boolean = when (intent.action) {
        Intent.ACTION_ASSIST, ACTION_QUICK_ASK -> true
        ACTION_INTERNAL -> isPrivateShortcut(intent) && !wantsScreenshot(intent) &&
            intent.getStringExtra(EXTRA_INITIAL_TEXT).isNullOrBlank()
        else -> false
    }

    internal fun isPrivateShortcut(intent: Intent?): Boolean = intent?.action == ACTION_INTERNAL &&
        intent.component?.className == QuickAskActivity::class.java.name

    internal fun wantsScreenshot(intent: Intent?): Boolean = isPrivateShortcut(intent) &&
        intent?.getBooleanExtra(EXTRA_ATTACH_SCREENSHOT, false) == true

    internal fun extractWakeupRequest(
        intent: Intent?,
        requestId: Int,
        defaultAutoStartVoice: Boolean = false,
    ): WakeupRequest? {
        if (intent == null) return null
        val initialText = intent.getStringExtra(EXTRA_INITIAL_TEXT)?.takeIf { it.isNotEmpty() }
            ?: if (intent.action == Intent.ACTION_ASSIST) intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotEmpty() } else null
        val autoSend = intent.getBooleanExtra(EXTRA_AUTO_SEND, false)
        val autoStartVoice = intent.getBooleanExtra(EXTRA_AUTO_START_VOICE, false) || defaultAutoStartVoice
        if (initialText == null && !autoStartVoice) return null
        return WakeupRequest(
            id = requestId,
            initialText = initialText,
            autoSend = autoSend,
            autoStartVoice = autoStartVoice,
        )
    }

    internal fun accepts(context: Context, action: String?, caller: String?): Boolean = when (action) {
        Intent.ACTION_ASSIST, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_PROCESS_TEXT -> true
        ACTION_INTERNAL -> true // The target Activity is not exported.
        ACTION_QUICK_ASK -> caller != null && runCatching {
            // callingPackage is supplied by Android's Activity result relationship, never extras/referrer.
            // This is only permission to open visible UI, not Hook installation or a callback.
            // Hook package/scoping policy is deliberately not relaxed by a UI wakeup contract.
            require(caller !in setOf("android", "com.android.systemui", "com.android.settings", "com.android.phone"))
            context.packageManager.getApplicationInfo(caller, 0)
        }.isSuccess
        else -> false
    }
}
