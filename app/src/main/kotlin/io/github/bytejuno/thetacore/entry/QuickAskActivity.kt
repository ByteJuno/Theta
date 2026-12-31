package io.github.bytejuno.thetacore.entry

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import kotlinx.coroutines.*
import kotlin.coroutines.resume

/** Public aliases admit only share/assist/UI wakeup actions. The implementation component is private. */
class QuickAskActivity : ComponentActivity() {
    private val host get() = application as ThetaApplication
    private var capturing by mutableStateOf(false)
    private var message by mutableStateOf<Int?>(null)
    private var resumed by mutableStateOf(false)
    private var receiving by mutableStateOf(false)
    private var retryShare by mutableStateOf(false)
    private var expandedPendingShare = false
    private var consumed = false
    private var importJob: Job? = null
    private var captureJob: Job? = null
    internal var assistantId by mutableStateOf<String?>(null)
        private set
    private var entrySession by mutableStateOf<String?>(null)
    private var temporaryTarget = false
    private var shareRequestId = restoredShareRequestId(null)
    private var pendingWakeup by mutableStateOf<WakeupRequest?>(null)
    private var shortcutConsumed = false
    private var shortcutCaptureConsumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!QuickEntryContract.accepts(this, intent?.action, callingPackage)) { finish(); return }
        // ACTION_INTERNAL is only valid when Android resolved the private implementation component.
        if (intent.action == QuickEntryContract.ACTION_INTERNAL && intent.component?.className != javaClass.name) {
            finish(); return
        }
        if (savedInstanceState == null && QuickEntryContract.followsWakeupDestination(intent)) {
            val wakeupPrefs = WakeupPreferences.inDirectory(noBackupFilesDir).read()
            val wakeup = if (intent.action == Intent.ACTION_ASSIST) QuickEntryContract.extractWakeupRequest(
                intent = intent,
                requestId = 1,
                defaultAutoStartVoice = wakeupPrefs.autoStartVoice,
            ) else null
            if (wakeupPrefs.destination == WakeupDestination.FULL_CHAT) {
                startActivity(
                    fullChatIntent(
                        activity = this,
                        pendingShare = false,
                        startNew = true,
                        initialText = wakeup?.initialText,
                        autoSend = wakeup?.autoSend == true,
                        autoStartVoice = wakeup?.autoStartVoice == true,
                    ),
                )
                finish()
                return
            }
            pendingWakeup = wakeup
        }
        consumed = savedInstanceState?.getBoolean("share_consumed") == true
        shareRequestId = restoredShareRequestId(savedInstanceState)
        message = savedInstanceState?.getInt("entry_message")?.takeIf { it != 0 }
        entrySession = savedInstanceState?.getString("entry_session")
        temporaryTarget = entrySession == null || savedInstanceState?.getBoolean("entry_temporary") == true
        expandedPendingShare = savedInstanceState?.getBoolean("share_expanded_pending") == true
        retryShare = expandedPendingShare && savedInstanceState?.getBoolean("share_retry") == true
        shortcutConsumed = savedInstanceState?.getBoolean(QuickEntryContract.SAVED_SHORTCUT_CONSUMED) == true
        shortcutCaptureConsumed = savedInstanceState?.getBoolean(QuickEntryContract.SAVED_CAPTURE_CONSUMED) == true
        if (QuickEntryContract.isPrivateShortcut(intent) && !shortcutConsumed) {
            pendingWakeup = QuickEntryContract.extractWakeupRequest(intent, 1)?.copy(autoSend = false, autoStartVoice = false)
        }
        // Explicit Android shares retain their existing receipt-bound destination across recreation.
        val share = intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_PROCESS_TEXT)
        val restored = savedInstanceState?.getString("assistant_session")
        if (!share) lifecycleScope.launch {
            try {
                assistantId = host.chat.assistantSession(restored, fresh = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                android.widget.Toast.makeText(this@QuickAskActivity, R.string.chat_operation_failed, android.widget.Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        enableEdgeToEdge()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContent {
            val drafts = rememberChatComposerDrafts(host.chat)
            LaunchedEffect(host) {
                try { host.plugins.restore() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { message = R.string.chat_operation_failed }
            }
            ThetaTheme(manager = host.plugins) {
                val id = assistantId
                if (!share && id == null) return@ThetaTheme
                val selected by host.chat.state.collectAsState()
                // Never show a different chat's composer underneath a failed or pending share.
                if (share && (entrySession == null || selected.sessionId != entrySession)) {
                    if (!receiving) ShareUnavailable(
                        if (message == R.string.quick_share_ready) R.string.quick_share_session_unavailable
                        else message ?: R.string.quick_share_invalid,
                        if (retryShare || message == R.string.quick_share_ready) ::receiveShare else null,
                        ::finish,
                    )
                    return@ThetaTheme
                }
                val current = id?.let(selected::forAssistant) ?: selected
                var wasSelected by remember(id) { mutableStateOf(false) }
                LaunchedEffect(selected.sessionId) {
                    if (id == null) return@LaunchedEffect
                    if (selected.sessionId == id) wasSelected = true
                    else if (wasSelected && !receiving) finish()
                }
                Box(Modifier.fillMaxSize()) {
                    LaunchedEffect(current.sessionId, current.loading, resumed, pendingWakeup) {
                        if (resumed && !current.loading && current.sessionId != null && pendingWakeup == null &&
                            !shortcutCaptureConsumed && QuickEntryContract.wantsScreenshot(intent)) {
                            shortcutCaptureConsumed = true
                            capture()
                            if (!capturing) message = R.string.quick_capture_failed
                        }
                    }
                    ChatRoute(
                        host,
                        drafts,
                        resumed,
                        QuickEntryControls(::expand, ::finish, ::capture, capturing,
                            message, if (retryShare && !receiving) ::receiveShare else null, receiving,
                            requestKeyboard = !QuickEntryContract.wantsScreenshot(intent) && pendingWakeup == null,
                            assistantId = id),
                        ::expand,
                        wakeupRequest = pendingWakeup,
                        onWakeupConsumed = { shortcutConsumed = true; pendingWakeup = null },
                    )
                    io.github.bytejuno.thetacore.overlay.ForegroundControlHint(host.floatingProgress)
                }
            }
        }
        if (share && !retryShare) receiveShare()
    }

    override fun onResume() { super.onResume(); resumed = true }
    override fun onPause() { resumed = false; super.onPause() }
    override fun onStop() { captureJob?.cancel(); super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(QuickEntryContract.SAVED_SHORTCUT_CONSUMED, shortcutConsumed)
        outState.putBoolean(QuickEntryContract.SAVED_CAPTURE_CONSUMED, shortcutCaptureConsumed)
        outState.putBoolean("share_consumed", consumed)
        outState.putString("share_request_id", shareRequestId)
        outState.putInt("entry_message", message ?: 0)
        outState.putString("assistant_session", assistantId)
        outState.putString("entry_session", entrySession)
        outState.putBoolean("entry_temporary", temporaryTarget)
        outState.putBoolean("share_retry", retryShare)
        outState.putBoolean("share_expanded_pending", expandedPendingShare)
        super.onSaveInstanceState(outState)
    }

    private fun receiveShare() {
        if (receiving) return
        val parsed = parseSharedContent(intent, packageName)
        if (parsed !is SharedContentResult.Content) {
            consumed = true
            if (parsed == SharedContentResult.Invalid || intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE))
                message = R.string.quick_share_invalid
            return
        }
        receiving = true
        expandedPendingShare = false
        retryShare = false
        message = null
        importJob = lifecycleScope.launch {
            try {
                val id = host.chat.shortcutSession(shareRequestId, entrySession, temporaryTarget)
                val drafts = host.chat.composerDrafts
                val delivered = drafts.sharedImportSession(shareRequestId)
                entrySession = id
                if (drafts.readDeleted(listOf(id)).isNotEmpty()) { consumed = true; message = R.string.quick_share_invalid; return@launch }
                focusShareSession(id)
                // A prior Activity's cancellation cleanup may still own the parser lease.
                if (delivered == null) {
                    importSharedContentOnce(parsed.value, drafts, id, shareRequestId) { DocumentImport.loadShared(this@QuickAskActivity, it) }
                    val sharePayload = buildSharedContentEventPayload(intent, parsed.value, runCatching { referrer?.host }.getOrNull())
                    host.automation.onSharedContent(sharePayload.sourcePackage, sharePayload.mimeType, sharePayload.title, sharePayload.text)
                }
                // A different surface may have switched during parser IO. Locate the durable
                // target before reporting success, including receipt-only restored deliveries.
                focusShareSession(id)
                consumed = true
                message = R.string.quick_share_ready
            } catch (_: ShareSessionUnavailable) {
                retryShare = true; message = R.string.quick_share_session_unavailable
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                retryShare = true; message = R.string.quick_share_invalid
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { retryShare = true; message = R.string.quick_share_invalid }
            finally { receiving = false }
        }
    }

    private class ShareSessionUnavailable : Exception()

    private suspend fun focusShareSession(id: String) {
        if (host.chat.state.value.sessionId != id) host.chat.select(id).join()
        if (host.chat.state.value.sessionId != id) throw ShareSessionUnavailable()
    }

    private fun expand() {
        if (capturing || receiving) return
        receiving = true
        importJob = lifecycleScope.launch {
            try {
                (assistantId ?: entrySession)?.let { focusShareSession(it) }
                host.chat.composerDrafts.checkpoint()
                expandedPendingShare = retryShare
                startActivity(fullChatIntent(this@QuickAskActivity, pendingShare = retryShare))
                if (!retryShare) finish()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { retryShare = true; message = R.string.quick_share_session_unavailable }
            finally { receiving = false }
        }
    }

    private fun capture() {
        if (capturing || receiving || importJob?.isActive == true) return
        val selected = host.chat.state.value
        val state = assistantId?.let(selected::forAssistant) ?: selected
        val id = state.sessionId ?: return
        val drafts = host.chat.composerDrafts
        val draft = drafts[id]
        if (!chatComposerAvailability(state, false, draft).edit || draft.images.size >= MAX_USER_IMAGES_PER_MESSAGE) return
        capturing = true; draft.entryImporting = true; message = null
        captureJob = lifecycleScope.launch {
            val decor = window.decorView
            try {
                // Hide the entire translucent assistant, including its scrim, before capture.
                val ime = WindowInsetsCompat.Type.ime()
                if (ViewCompat.getRootWindowInsets(decor)?.isVisible(ime) == true) {
                    WindowCompat.getInsetsController(window, decor).hide(ime)
                    withTimeout(1000) {
                        while (ViewCompat.getRootWindowInsets(decor)?.getInsets(ime)?.bottom != 0) awaitFrame()
                    }
                }
                decor.visibility = View.INVISIBLE
                awaitFrame(); awaitFrame()
                val image = captureQuickAttachment(host.hostTools(), id)
                if (drafts.isLiveDraft(id, draft)) {
                    // A previously launched picker can fill the draft while capture waits.
                    require(draft.images.size < MAX_USER_IMAGES_PER_MESSAGE)
                    draft.images = draft.images + image
                    drafts.checkpoint()
                }
            } catch (_: TimeoutCancellationException) { message = R.string.quick_capture_failed }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.quick_capture_failed }
            finally { decor.visibility = View.VISIBLE; draft.entryImporting = false; capturing = false }
        }
    }
}

internal fun restoredShareRequestId(state: Bundle?): String =
    state?.getString("share_request_id") ?: java.util.UUID.randomUUID().toString()

private suspend fun awaitFrame() = suspendCancellableCoroutine<Unit> { continuation ->
    android.view.Choreographer.getInstance().postFrameCallback { if (continuation.isActive) continuation.resume(Unit) }
}
