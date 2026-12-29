package io.github.bytejuno.thetacore.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

internal const val RECOGNIZER_BIND = "android.permission.BIND_SPEECH_RECOGNITION_SERVICE"

/** Only the selected provider or a protected system service may receive dictation. */
internal fun selectRecognizer(own: String, selected: ComponentName?, candidates: List<ServiceInfo>): ComponentName? {
    var fallback: ComponentName? = null
    for (service in candidates) {
        if (!service.enabled || !service.exported || service.packageName == own ||
            service.applicationInfo?.enabled == false) continue
        val name = ComponentName(service.packageName, service.name)
        if (name == selected) return name
        val system = (service.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM != 0
        if (system && service.permission == RECOGNIZER_BIND && fallback == null) fallback = name
    }
    return fallback
}

internal fun externalRecognizer(context: Context): SpeechRecognizer? {
    val app = context.applicationContext
    val selected = runCatching {
        Settings.Secure.getString(app.contentResolver, "voice_recognition_service")?.let(ComponentName::unflattenFromString)
    }.getOrNull()
    val candidates = app.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE),
        PackageManager.ResolveInfoFlags.of(0)).mapNotNull { it.serviceInfo }
    val target = selectRecognizer(app.packageName, selected, candidates)
    return when {
        target != null -> SpeechRecognizer.createSpeechRecognizer(app, target)
        SpeechRecognizer.isOnDeviceRecognitionAvailable(app) -> SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
        else -> null
    }
}

/** Android assistant compatibility. Always delegate without consulting Theta cloud profiles. */
class ThetaRecognitionService : RecognitionService() {
    private val sessions = RecognitionSessions<Callback, Relay>()

    override fun onStartListening(recognizerIntent: Intent, callback: Callback) {
        if (sessions.busy) {
            runCatching { callback.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY) }
            return
        }
        val recognizer = runCatching { externalRecognizer(this) }.getOrNull()
        if (recognizer == null) {
            runCatching { callback.error(SpeechRecognizer.ERROR_CLIENT) }
            return
        }
        val relay = Relay(callback, recognizer)
        sessions.start(callback, relay)
        runCatching {
            recognizer.setRecognitionListener(relay)
            recognizer.startListening(recognizerIntent)
        }.onFailure { relay.onError(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onStopListening(callback: Callback) {
        val relay = sessions.forCaller(callback) ?: return
        runCatching { relay.recognizer.stopListening() }.onFailure { relay.onError(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onCancel(callback: Callback) {
        sessions.forCaller(callback)?.release(cancel = true)
    }

    override fun onDestroy() {
        sessions.active?.release(cancel = true)
        super.onDestroy()
    }

    private inner class Relay(val callback: Callback, val recognizer: SpeechRecognizer) : RecognitionListener {
        fun release(cancel: Boolean) {
            if (!sessions.end(this)) return
            if (cancel) runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }

        private fun forward(last: Boolean = false, action: Callback.() -> Unit) {
            if (sessions.active !== this) return
            val failed = runCatching { action(callback) }.isFailure
            if (last || failed) release(cancel = failed)
        }

        override fun onReadyForSpeech(params: Bundle?) = forward { readyForSpeech(params ?: Bundle()) }
        override fun onBeginningOfSpeech() = forward { beginningOfSpeech() }
        override fun onRmsChanged(rmsdB: Float) = forward { rmsChanged(rmsdB) }
        override fun onBufferReceived(buffer: ByteArray?) = forward { if (buffer != null) bufferReceived(buffer) }
        override fun onEndOfSpeech() = forward { endOfSpeech() }
        override fun onPartialResults(partialResults: Bundle?) = forward { partialResults(partialResults ?: Bundle()) }
        override fun onResults(results: Bundle?) = forward(last = true) { results(results ?: Bundle()) }
        override fun onError(error: Int) = forward(last = true) { error(error) }
        override fun onSegmentResults(segmentResults: Bundle) = forward { segmentResults(segmentResults) }
        override fun onEndOfSegmentedSession() = forward(last = true) { endOfSegmentedSession() }
        override fun onLanguageDetection(results: Bundle) {
            if (Build.VERSION.SDK_INT >= 34) forward { languageDetection(results) }
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

/** Both the caller and the delegate use identity. Late results cannot end a newer session. */
internal class RecognitionSessions<C : Any, D : Any> {
    private var caller: C? = null
    var active: D? = null
        private set
    val busy get() = active != null

    fun start(callback: C, delegate: D) {
        check(!busy)
        caller = callback
        active = delegate
    }

    fun forCaller(callback: C): D? = active.takeIf { caller === callback }

    fun end(delegate: D): Boolean {
        if (active !== delegate) return false
        active = null
        caller = null
        return true
    }
}
