package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// An unopened assistant must not inherit messages, approvals or busy state from the main chat.
internal fun ChatState.forAssistant(id: String): ChatState =
    if (sessionId == id) this else ChatState(sessionId = id, loading = false)

@Composable
internal fun ChatRoute(host: ThetaApplication, drafts: ChatComposerDrafts, resumed: Boolean = true,
    quick: io.github.bytejuno.thetacore.entry.QuickEntryControls? = null,
    onPlugins: () -> Unit,
    onPluginsData: (() -> Unit)? = null,
    onDiscoverMagpie: (() -> Unit)? = null,
    onOpenExternalSession: (io.github.bytejuno.thetacore.sdk.ExternalSessionGroup, String) -> Unit = { _, _ -> },
    onOpenPluginPage: ((io.github.bytejuno.thetacore.sdk.SettingsPage) -> Unit)? = null,
    wakeupRequest: io.github.bytejuno.thetacore.entry.WakeupRequest? = null,
    onWakeupConsumed: () -> Unit = {}, remote: RemoteRoute? = null) {
    val context = LocalContext.current
    val owner = remember(host) { host.chat }
    val launchTask = rememberChatTaskLauncher(host)
    val current by owner.state.collectAsState()
    // A new full-screen wakeup or script prompt gets a clean composer before text, voice,
    // or automatic submission can run. Expansions and task notifications have no request.
    val freshRequest = wakeupRequest?.takeIf { quick == null }
    // Selection can finish on IO before this composition can save the result. Save the
    // request identity before launching IO, including for two identical prompts.
    val delivery = freshRequest?.let { request ->
        key(request.id) { rememberSaveable { java.util.UUID.randomUUID().toString() } }
    }
    var target by remember(delivery) { mutableStateOf<String?>(null) }
    val consumeRequest by rememberUpdatedState(onWakeupConsumed)
    LaunchedEffect(delivery, resumed) {
        if (!resumed || delivery == null || target != null) return@LaunchedEffect
        try {
            target = owner.wakeupSession(delivery)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            android.widget.Toast.makeText(context, R.string.chat_operation_failed, android.widget.Toast.LENGTH_SHORT).show()
            consumeRequest()
        }
    }
    if (freshRequest != null && target == null) return
    if (freshRequest != null && current.sessionId != target) {
        // collectAsState can trail a successful selection by a frame. Only cancel
        // when another selection has really replaced this request at the owner.
        LaunchedEffect(freshRequest, target) {
            if (owner.state.value.sessionId != target) {
                android.widget.Toast.makeText(context, R.string.chat_operation_failed, android.widget.Toast.LENGTH_SHORT).show()
                consumeRequest()
            }
        }
        return
    }
    val state = quick?.assistantId?.let(current::forAssistant) ?: current
    val composer = drafts[state.sessionId]
    AutoSaveChatDraft(drafts, state.sessionId, composer)
    var pickerSession by rememberSaveable { mutableStateOf<String?>(null) }
    val session = state.sessionId
    val execution = state.executionId
    var frame by remember(owner, session, execution, state.active) { mutableStateOf<ChatStreamFrame?>(null) }
    LaunchedEffect(owner, session, execution, state.active, resumed, remote == null) {
        if (resumed && remote == null && state.active && session != null && execution != null) {
            while (true) {
                frame = owner.streamFrame(session, execution)
                kotlinx.coroutines.delay(16L)
            }
        }
    }
    val uiScope = rememberCoroutineScope()
    val modelSelection = io.github.bytejuno.thetacore.provider.rememberChatModelSelection(
        host.providerSettings,
        host.plugins.modelProviders,
        host.sessionChatModels, state.sessionId,
        quick = if (quick != null) host.quickChatModels else null,
    )
    val modelState by key(modelSelection) { modelSelection.state.collectAsState() }
    val approvalSettings by host.approvalSettings.state.collectAsState()
    LaunchedEffect(host.approvalSettings) {
        withContext(Dispatchers.IO) { runCatching { host.approvalSettings.ensureLoaded() } }
    }
    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_USER_IMAGES_PER_MESSAGE).composerPicker(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val id = pickerSession
        uiScope.launch {
            val target = drafts.pickerTarget(id) { owner.open().join() } ?: return@launch
            target.error = null
            val remaining = MAX_USER_IMAGES_PER_MESSAGE - target.images.size
            if (remaining <= 0) {
                target.error = R.string.chat_image_limit
                return@launch
            }
            val selected = uris.take(remaining)
            if (uris.size > remaining) target.error = R.string.chat_image_limit
            drafts.retain(id, target).use {
                val loaded = withContext(Dispatchers.IO) {
                    val added = mutableListOf<PendingUserImage>()
                    var invalid = false
                    for (uri in selected) {
                        try {
                            val bytes = context.contentResolver.openInputStream(uri)?.use { readBoundedImageStream(it) }
                                ?: throw IllegalArgumentException()
                            val valid = validateAndDecodeAndroidUserImage(bytes)
                            added += PendingUserImage(mimeType = valid.mimeType, bytes = valid.bytes)
                        } catch (_: Exception) {
                            invalid = true
                        }
                    }
                    added to invalid
                }
                if (loaded.first.isNotEmpty() && drafts.isLiveDraft(id, target)) {
                    target.images = (target.images + loaded.first).take(MAX_USER_IMAGES_PER_MESSAGE)
                }
                if (loaded.second && drafts.isLiveDraft(id, target)) target.error = R.string.chat_image_invalid
            }
        }
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview().composerPicker()) { bitmap ->
        if (bitmap == null) return@rememberLauncherForActivityResult
        val id = pickerSession
        uiScope.launch {
            val target = drafts.pickerTarget(id) { owner.open().join() } ?: return@launch
            target.error = null
            if (target.images.size >= MAX_USER_IMAGES_PER_MESSAGE) {
                target.error = R.string.chat_image_limit
                return@launch
            }
            drafts.retain(id, target).use {
                val captured = withContext(Dispatchers.IO) {
                    runCatching { encodeCameraBitmapToPng(bitmap) }.getOrNull()
                }
                if (captured != null && drafts.isLiveDraft(id, target)) {
                    target.images = (target.images + PendingUserImage(mimeType = captured.mimeType, bytes = captured.bytes))
                        .take(MAX_USER_IMAGES_PER_MESSAGE)
                } else if (captured == null && drafts.isLiveDraft(id, target)) {
                    target.error = R.string.chat_image_invalid
                }
            }
        }
    }
    // Android requires the declared camera permission even for ACTION_IMAGE_CAPTURE.
    val photoPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && remote == null && pickerSession == state.sessionId) {
            runCatching { cameraLauncher.launch(null) }.onFailure { composer.error = R.string.chat_image_invalid }
        } else if (!granted) composer.error = R.string.pair_camera_unavailable
    }
    LaunchedEffect(owner, quick?.assistantId) { if (quick?.assistantId == null) owner.open() }
    var wasResumed by remember { mutableStateOf(resumed) }
    LaunchedEffect(drafts, resumed) {
        if (resumed && !wasResumed) {
            reconcileDraftsAsync(drafts, state.sessionId, state.acceptedDraft)
        }
        wasResumed = resumed
    }
    val files = rememberDocumentPicker(drafts, state.sessionId, owner)
    ChatRouteSurface(host, drafts, state, composer, frame?.text.orEmpty(), frame?.reasoning.orEmpty(), modelSelection, modelState, approvalSettings,
        launchTask, onPlugins, quick, onOpenExternalSession = onOpenExternalSession, remote = remote,
        wakeupRequest = wakeupRequest, wakeupResumed = resumed, onWakeupConsumed = onWakeupConsumed,
        onPluginsData = onPluginsData,
        onDiscoverMagpie = onDiscoverMagpie,
        onOpenPluginPage = onOpenPluginPage,
        gallery = { composer.error = null; pickerSession = state.sessionId
            photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        camera = { composer.error = null; pickerSession = state.sessionId; photoPermission.launch(android.Manifest.permission.CAMERA) }, files = files)
}
