package io.github.bytejuno.thetacore.entry

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.ui.theme.thetaShape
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
    private var entrySession by mutableStateOf<String?>(null)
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
        if (intent.action == Intent.ACTION_ASSIST && savedInstanceState == null) {
            val wakeupPrefs = WakeupPreferences.inDirectory(noBackupFilesDir).read()
            val wakeup = QuickEntryContract.extractWakeupRequest(
                intent = intent,
                requestId = 1,
                defaultAutoStartVoice = wakeupPrefs.autoStartVoice,
            )
            if (wakeupPrefs.destination == WakeupDestination.FULL_CHAT) {
                startActivity(
                    fullChatIntent(
                        activity = this,
                        pendingShare = false,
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
        expandedPendingShare = savedInstanceState?.getBoolean("share_expanded_pending") == true
        retryShare = expandedPendingShare && savedInstanceState?.getBoolean("share_retry") == true
        shortcutConsumed = savedInstanceState?.getBoolean(QuickEntryContract.SAVED_SHORTCUT_CONSUMED) == true
        shortcutCaptureConsumed = savedInstanceState?.getBoolean(QuickEntryContract.SAVED_CAPTURE_CONSUMED) == true
        if (QuickEntryContract.isPrivateShortcut(intent) && !shortcutConsumed) {
            pendingWakeup = QuickEntryContract.extractWakeupRequest(intent, 1)?.copy(autoSend = false, autoStartVoice = false)
        }
        val bounds = windowManager.currentWindowMetrics.bounds
        val density = resources.displayMetrics.density
        val targetHeight = (bounds.height() / density * .6f).coerceAtLeast(360f).dp
        setContent {
            val drafts = rememberChatComposerDrafts(host.chat)
            LaunchedEffect(host) {
                try { host.plugins.restore() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { message = R.string.chat_operation_failed }
            }
            ThetaTheme(manager = host.plugins) {
                val current by host.chat.state.collectAsState()
                val expandedSheet = quickEntryExpanded(current)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (expandedSheet) Modifier.height(targetHeight) else Modifier.heightIn(max = targetHeight)),
                    shape = thetaShape(Corner.DOCK),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        1.dp,
                        io.github.bytejuno.thetacore.voice.geminiAccentBrush(active = current.active, alpha = 0.42f),
                    ),
                    tonalElevation = 4.dp,
                    shadowElevation = 10.dp,
                ) {
                    LaunchedEffect(current.sessionId, current.loading, resumed, pendingWakeup) {
                        if (resumed && !current.loading && current.sessionId != null && pendingWakeup == null &&
                            !shortcutCaptureConsumed && QuickEntryContract.wantsScreenshot(intent)) {
                            shortcutCaptureConsumed = true
                            capture()
                            if (!capturing) message = R.string.quick_capture_failed
                        }
                    }
                    val misplaced = message == R.string.quick_share_ready && entrySession != current.sessionId
                    ChatRoute(
                        host,
                        drafts,
                        resumed,
                        QuickEntryControls(::expand, ::finish, ::capture, capturing,
                            if (misplaced) R.string.quick_share_session_unavailable else message,
                            if ((retryShare || misplaced) && !receiving) ::receiveShare else null, receiving),
                        ::expand,
                        wakeupRequest = pendingWakeup,
                        onWakeupConsumed = { shortcutConsumed = true; pendingWakeup = null },
                    )
                }
            }
        }
        // Installing the decor for a floating activity resets the theme's window layout.
        val gap = (10 * density).toInt()
        val width = (bounds.width() - 2 * gap).coerceIn(1, (640 * density).toInt())
        window.attributes = window.attributes.apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = gap
        }
        // Let WindowManager shorten the sheet when the IME leaves less than the target height.
        window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        if (!retryShare) receiveShare()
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
        outState.putString("entry_session", entrySession)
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
                host.chat.open().join()
                val drafts = host.chat.composerDrafts
                val delivered = drafts.sharedImportSession(shareRequestId)
                val id = requireNotNull(delivered ?: entrySession ?: host.chat.state.value.sessionId)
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
                entrySession?.let { focusShareSession(it) }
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
        val state = host.chat.state.value
        val id = state.sessionId ?: return
        val drafts = host.chat.composerDrafts
        val draft = drafts[id]
        if (!chatComposerAvailability(state, false, draft).edit || draft.images.size >= MAX_USER_IMAGES_PER_MESSAGE) return
        capturing = true; draft.entryImporting = true; message = null
        captureJob = lifecycleScope.launch {
            val decor = window.decorView
            try {
                // Remove the sheet and dim layer before capture; wait for traversal to submit it.
                window.setDimAmount(0f); decor.visibility = View.INVISIBLE
                awaitFrame(); awaitFrame()
                val image = captureQuickAttachment(host.hostTools(), id)
                if (drafts.isLiveDraft(id, draft)) {
                    // A previously launched picker can fill the draft while capture waits.
                    require(draft.images.size < MAX_USER_IMAGES_PER_MESSAGE)
                    draft.images = draft.images + image
                    drafts.checkpoint()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.quick_capture_failed }
            finally { decor.visibility = View.VISIBLE; window.setDimAmount(.32f); draft.entryImporting = false; capturing = false }
        }
    }
}

internal fun restoredShareRequestId(state: Bundle?): String =
    state?.getString("share_request_id") ?: java.util.UUID.randomUUID().toString()

private suspend fun awaitFrame() = suspendCancellableCoroutine<Unit> { continuation ->
    android.view.Choreographer.getInstance().postFrameCallback { if (continuation.isActive) continuation.resume(Unit) }
}
