package io.github.bytejuno.thetacore.entry

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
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
    private var assistantJob: Job? = null
    internal var assistantId by mutableStateOf<String?>(null)
        private set
    private var entrySession by mutableStateOf<String?>(null)
    private var temporaryTarget = false
    private var shareRequestId = restoredShareRequestId(null)
    private val entryWakeup by viewModels<PendingWakeup>()
    private var delivery: ShareDelivery? = null
    private var captureRequested = false
    private var shortcutCaptureConsumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!acceptsEntry(intent)) { finish(); return }
        enableEdgeToEdge()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        openEntry(savedInstanceState)
    }

    // A widget, tile or voice interaction can bring the same task back to the front.
    // Only recreation restores a request. A new intent always has its own draft and receipt.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!acceptsEntry(intent)) return
        assistantJob?.cancel()
        importJob?.cancel()
        captureJob?.cancel()
        assistantId = null
        entryWakeup.replace(null)
        capturing = false
        receiving = false
        window.decorView.visibility = View.VISIBLE
        setIntent(intent)
        openEntry(null)
    }

    private fun acceptsEntry(request: Intent): Boolean =
        QuickEntryContract.accepts(this, request.action, callingPackage) &&
            (request.action != QuickEntryContract.ACTION_INTERNAL || QuickEntryContract.isPrivateShortcut(request))

    private fun openEntry(savedInstanceState: Bundle?) {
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
            entryWakeup.replace(wakeup)
        }
        consumed = savedInstanceState?.getBoolean(QuickEntryContract.SAVED_SHARE_CONSUMED) == true
        shareRequestId = restoredShareRequestId(savedInstanceState)
        message = savedInstanceState?.getInt(QuickEntryContract.SAVED_ENTRY_MESSAGE)?.takeIf { it != 0 }
        entrySession = savedInstanceState?.getString(QuickEntryContract.SAVED_ENTRY_SESSION)
        temporaryTarget = entrySession == null || savedInstanceState?.getBoolean(QuickEntryContract.SAVED_ENTRY_TEMPORARY) == true
        expandedPendingShare = savedInstanceState?.getBoolean(QuickEntryContract.SAVED_SHARE_EXPANDED_PENDING) == true
        retryShare = expandedPendingShare && savedInstanceState?.getBoolean(QuickEntryContract.SAVED_SHARE_RETRY) == true
        // Only an explicit new request can authorize capturing the app behind this window.
        shortcutCaptureConsumed = false
        captureRequested = savedInstanceState == null && QuickEntryContract.wantsScreenshot(intent)
        if (savedInstanceState != null) {
            entryWakeup.restore(savedInstanceState, intent.takeIf {
                it.action == Intent.ACTION_ASSIST || QuickEntryContract.isPrivateShortcut(it)
            })
        } else if (QuickEntryContract.isPrivateShortcut(intent)) {
            entryWakeup.replace(QuickEntryContract.extractWakeupRequest(intent, 1)?.copy(autoSend = false, autoStartVoice = false))
        }
        // Explicit Android shares retain their existing receipt-bound destination across recreation.
        delivery = entryWakeup.bindShare(savedInstanceState, intent, packageName) { runCatching { referrer?.host }.getOrNull() }
        val share = delivery != null
        val restored = savedInstanceState?.getString(QuickEntryContract.SAVED_ASSISTANT_SESSION)
        if (!share) assistantJob = lifecycleScope.launch {
            try {
                assistantId = host.chat.assistantSession(restored, fresh = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                android.widget.Toast.makeText(this@QuickAskActivity, R.string.chat_operation_failed, android.widget.Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        val requestId = shareRequestId
        setContent { key(requestId) { EntryContent(share) } }
        if (share && !retryShare) receiveShare()
    }

    @Composable
    private fun EntryContent(share: Boolean) {
        val drafts = rememberChatComposerDrafts(host.chat)
        LaunchedEffect(host) {
            try { host.plugins.restore() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.chat_operation_failed }
        }
        ThetaTheme(manager = host.plugins) {
            val id = assistantId
            val pendingWakeup = entryWakeup.request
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
                        captureRequested && !shortcutCaptureConsumed) {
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
                        requestKeyboard = !captureRequested && pendingWakeup == null,
                        assistantId = id),
                    ::expand,
                    wakeupRequest = pendingWakeup,
                    onWakeupConsumed = { entryWakeup.consume(pendingWakeup) },
                )
                io.github.bytejuno.thetacore.overlay.ForegroundControlHint(host.floatingProgress)
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (resumed && !isFinishing && !capturing && !receiving) {
            host.floatingProgress.onUserLeavingForeground(this)
        }
    }

    override fun onResume() { super.onResume(); resumed = true }
    override fun onPause() { resumed = false; super.onPause() }
    override fun onStop() { captureJob?.cancel(); super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) {
        entryWakeup.save(outState)
        outState.putBoolean(QuickEntryContract.SAVED_SHARE_CONSUMED, consumed)
        outState.putString(QuickEntryContract.SAVED_SHARE_REQUEST_ID, shareRequestId)
        outState.putInt(QuickEntryContract.SAVED_ENTRY_MESSAGE, message ?: 0)
        outState.putString(QuickEntryContract.SAVED_ASSISTANT_SESSION, assistantId)
        outState.putString(QuickEntryContract.SAVED_ENTRY_SESSION, entrySession)
        outState.putBoolean(QuickEntryContract.SAVED_ENTRY_TEMPORARY, temporaryTarget)
        outState.putBoolean(QuickEntryContract.SAVED_SHARE_RETRY, retryShare)
        outState.putBoolean(QuickEntryContract.SAVED_SHARE_EXPANDED_PENDING, expandedPendingShare)
        super.onSaveInstanceState(outState)
    }

    private fun receiveShare() {
        if (receiving) return
        val incoming = delivery ?: return
        receiving = true
        expandedPendingShare = false
        retryShare = false
        message = null
        val requestId = shareRequestId
        importJob = lifecycleScope.launch {
            try {
                val id = if (incoming.content != null) {
                    host.chat.shortcutSession(requestId, entrySession, temporaryTarget)
                } else {
                    // A finished import can be reopened without its original Intent or URI grants.
                    host.chat.receivedShareSession(requestId) ?: run {
                        entrySession = null
                        message = R.string.quick_share_invalid
                        return@launch
                    }
                }
                currentCoroutineContext().ensureActive()
                val drafts = host.chat.composerDrafts
                val delivered = drafts.sharedImportSession(requestId)
                entrySession = id
                if (drafts.readDeleted(listOf(id)).isNotEmpty()) { consumed = true; message = R.string.quick_share_invalid; return@launch }
                focusShareSession(id)
                // A prior Activity's cancellation cleanup may still own the parser lease.
                if (delivered == null) {
                    importSharedContentOnce(requireNotNull(incoming.content), drafts, id, requestId) { DocumentImport.loadShared(this@QuickAskActivity, it) }
                    currentCoroutineContext().ensureActive()
                    val sharePayload = requireNotNull(incoming.event)
                    host.automation.onSharedContent(sharePayload.sourcePackage, sharePayload.mimeType, sharePayload.title, sharePayload.text)
                }
                // A different surface may have switched during parser IO. Locate the durable
                // target before reporting success, including receipt-only restored deliveries.
                focusShareSession(id)
                consumed = true
                message = R.string.quick_share_ready
            } catch (_: ShareSessionUnavailable) {
                currentCoroutineContext().ensureActive()
                retryShare = true; message = R.string.quick_share_session_unavailable
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                retryShare = true; message = R.string.quick_share_invalid
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                retryShare = true; message = R.string.quick_share_invalid
            }
            finally { if (requestId == shareRequestId) receiving = false }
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
        val requestId = shareRequestId
        importJob = lifecycleScope.launch {
            try {
                (assistantId ?: entrySession)?.let { focusShareSession(it) }
                host.chat.composerDrafts.checkpoint()
                expandedPendingShare = retryShare
                startActivity(fullChatIntent(this@QuickAskActivity, pendingShare = retryShare))
                if (!retryShare) finish()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                retryShare = true; message = R.string.quick_share_session_unavailable
            }
            finally { if (requestId == shareRequestId) receiving = false }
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
        val requestId = shareRequestId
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
                currentCoroutineContext().ensureActive()
                if (drafts.isLiveDraft(id, draft)) {
                    // A previously launched picker can fill the draft while capture waits.
                    require(draft.images.size < MAX_USER_IMAGES_PER_MESSAGE)
                    draft.images = draft.images + image
                    drafts.checkpoint()
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                message = R.string.quick_capture_failed
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                message = R.string.quick_capture_failed
            }
            finally {
                draft.entryImporting = false
                if (requestId == shareRequestId) { decor.visibility = View.VISIBLE; capturing = false }
            }
        }
    }
}

internal fun restoredShareRequestId(state: Bundle?): String =
    state?.getString(QuickEntryContract.SAVED_SHARE_REQUEST_ID) ?: java.util.UUID.randomUUID().toString()

private suspend fun awaitFrame() = suspendCancellableCoroutine<Unit> { continuation ->
    android.view.Choreographer.getInstance().postFrameCallback { if (continuation.isActive) continuation.resume(Unit) }
}
