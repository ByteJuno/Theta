package io.github.bytejuno.thetacore.entry

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

class ThetaVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = ThetaVoiceInteractionSession(this)
}

class ThetaVoiceInteractionSession(private val entryContext: Context) : VoiceInteractionSession(entryContext) {
    init {
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        openVoiceAssistEntry(
            intent = buildVoiceAssistWakeupIntent(entryContext, args),
            launchAssistant = { startAssistantActivity(it) },
            launchActivity = { entryContext.startActivity(it) },
            hide = { hide() },
        )
    }

    // System-provided screen content is deliberately neither inspected nor forwarded.
    override fun onHandleAssist(state: AssistState) = Unit
}

/** Only explicit draft text crosses into the existing ACTION_ASSIST routing contract. */
fun buildVoiceAssistWakeupIntent(context: Context, args: Bundle?): Intent {
    val text = sequenceOf(Intent.EXTRA_TEXT, "query", "prompt")
        .mapNotNull { key -> runCatching { args?.getCharSequence(key)?.toString() }.getOrNull() }
        .map { it.replace(VOICE_ASSIST_WHITESPACE, " ").trim() }
        .firstOrNull { it.isNotBlank() }
        ?.let { value ->
            var end = minOf(value.length, MAX_VOICE_ASSIST_TEXT)
            if (end < value.length && value[end - 1].isHighSurrogate() && value[end].isLowSurrogate()) end--
            value.substring(0, end).trimEnd()
        }
    return Intent(Intent.ACTION_ASSIST).apply {
        component = ComponentName(context, "io.github.bytejuno.thetacore.entry.AssistActivity")
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        putExtra(QuickEntryContract.EXTRA_AUTO_SEND, false)
        if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
    }
}

internal fun openVoiceAssistEntry(
    intent: Intent,
    launchAssistant: (Intent) -> Unit,
    launchActivity: (Intent) -> Unit,
    hide: () -> Unit,
) {
    try {
        runCatching { launchAssistant(intent) }.onFailure {
            runCatching { launchActivity(intent) }
        }
    } finally {
        // Even a denied fallback must release the session; binder failures must not crash it.
        runCatching { hide() }
    }
}

private const val MAX_VOICE_ASSIST_TEXT = 4000
private val VOICE_ASSIST_WHITESPACE = Regex("[\\p{javaWhitespace}\\p{Z}\\p{Cc}]+")
