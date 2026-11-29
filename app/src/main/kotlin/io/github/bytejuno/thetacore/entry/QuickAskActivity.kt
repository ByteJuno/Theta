package io.github.bytejuno.thetacore.entry

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import io.github.bytejuno.thetacore.MainActivity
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
    private var consumed = false
    private var importJob: Job? = null
    private var captureJob: Job? = null
    private var entrySession: String? = null
    private var shareRequestId = restoredShareRequestId(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!QuickEntryContract.accepts(this, intent?.action, callingPackage)) { finish(); return }
        // ACTION_INTERNAL is only valid when Android resolved the private implementation component.
        if (intent.action == QuickEntryContract.ACTION_INTERNAL && intent.component?.className != javaClass.name) {
            finish(); return
        }
        window.setGravity(Gravity.BOTTOM)
        window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * .58f).toInt())
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        consumed = savedInstanceState?.getBoolean("share_consumed") == true
        shareRequestId = restoredShareRequestId(savedInstanceState)
        message = savedInstanceState?.getInt("entry_message")?.takeIf { it != 0 }
        entrySession = savedInstanceState?.getString("entry_session")
        setContent {
            val drafts = rememberChatComposerDrafts(host.chat)
            LaunchedEffect(host) {
                try { host.plugins.restore() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { message = R.string.chat_operation_failed }
            }
            ThetaTheme(manager = host.plugins) {
                Surface(Modifier.fillMaxSize()) {
                    ChatRoute(host, drafts, resumed, QuickEntryControls(::expand, ::finish, ::capture, capturing, message), ::expand)
                }
            }
        }
        if (!consumed) receiveShare()
    }

    override fun onResume() { super.onResume(); resumed = true }
    override fun onPause() { resumed = false; super.onPause() }
    override fun onStop() { captureJob?.cancel(); super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("share_consumed", consumed)
        outState.putString("share_request_id", shareRequestId)
        outState.putInt("entry_message", message ?: 0)
        outState.putString("entry_session", entrySession)
        super.onSaveInstanceState(outState)
    }

    private fun receiveShare() {
        val parsed = parseSharedContent(intent, packageName)
        if (parsed !is SharedContentResult.Content) {
            consumed = true
            if (parsed == SharedContentResult.Invalid || intent.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE))
                message = R.string.quick_share_invalid
            return
        }
        importJob = lifecycleScope.launch {
            host.chat.open().join()
            try {
                val drafts = host.chat.composerDrafts
                val id = entrySession ?: host.chat.state.value.sessionId.also { entrySession = it }
                if (id == null) { message = R.string.chat_operation_failed; return@launch }
                if (drafts.sharedImportSession(shareRequestId) != null) {
                    consumed = true; message = R.string.quick_share_ready; return@launch
                }
                if (drafts.readDeleted(listOf(id)).isNotEmpty()) { consumed = true; message = R.string.quick_share_invalid; return@launch }
                // A prior Activity's cancellation cleanup may still own the parser lease.
                importSharedContentOnce(parsed.value, drafts, id, shareRequestId) { DocumentImport.loadShared(this@QuickAskActivity, it) }
                consumed = true
                message = R.string.quick_share_ready
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                message = R.string.quick_share_invalid
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = R.string.quick_share_invalid }
        }
    }

    private fun expand() {
        if (capturing || importJob?.isActive == true) return
        host.chat.composerDrafts.checkpoint()
        startActivity(Intent(this, MainActivity::class.java).setAction(QuickEntryContract.ACTION_FULL_CHAT)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    private fun capture() {
        if (capturing || importJob?.isActive == true) return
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
