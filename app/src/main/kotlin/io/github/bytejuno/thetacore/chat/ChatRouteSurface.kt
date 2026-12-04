package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.settings.*
import kotlinx.coroutines.*

@Composable
internal fun ChatRouteSurface(host: ThetaApplication, drafts: ChatComposerDrafts, state: ChatState,
    composer: ChatComposerDraft, stream: String, models: ChatModelSelection, modelState: ModelSelectionState,
    approval: ChatApprovalSettings, launchTask: (() -> Unit) -> Unit, onPlugins: () -> Unit,
    quick: io.github.bytejuno.thetacore.entry.QuickEntryControls? = null,
    onOpenExternalSession: (io.github.bytejuno.thetacore.sdk.ExternalSessionGroup, String) -> Unit = { _, _ -> },
    wakeupRequest: io.github.bytejuno.thetacore.entry.WakeupRequest? = null,
    onWakeupConsumed: () -> Unit = {},
    onPluginsData: (() -> Unit)? = null,
    gallery: () -> Unit, camera: () -> Unit, files: () -> Unit) {
    val owner = host.chat
    val requestNotifications = rememberChatNotificationRequest()
    val scope = rememberCoroutineScope()
    val persona = rememberChatPersonaSelection(host)
    val settings = rememberSettingsNavigator()
    val toolInputDrafts = remember { ToolInputDrafts() }
    SideEffect { toolInputDrafts.retain(state.toolInputs.values.map { it.id }.toSet()) }
    var operating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    fun locked(): Boolean = owner.state.value.let { it.active || it.pending || it.loading } ||
        operating || composer.importing || models.state.value.saving || persona.state.busy
    fun draftLocked(): Boolean = owner.state.value.let { it.loading || it.queued != null || (it.pending && !it.active) } ||
        operating || composer.importing || models.state.value.saving || persona.state.busy
    val exportSession = rememberSessionExporter(host, ::locked)
    fun backSettings() = backFromSettings(settings, { owner.latest() }, persona::load)
    val externalGroups = host.plugins.plugins.flatMap { it.externalSessionGroups }
    val snapshot = ChatUiSnapshot(state.copy(loading = state.loading || operating), modelState, approval,
        persona.state, stream, ChatDraftSnapshot(composer.input, composer.images.toList(), composer.error, composer.documents.toList(), composer.importing),
        host.plugins.plugins.count { it.enabled } + host.plugins.dataInventory.count { it.state.enabled },
        externalSessionGroups = externalGroups)
    fun operation(block: suspend () -> Unit) {
        if (locked()) return
        operating = true
        scope.launch { try { block() } finally { operating = false } }
    }
    val actions = ChatUiActions(
        newSession = { operation { owner.newSession().join() } },
        selectSession = { id -> operation { owner.select(id).join() } },
        deleteSession = { id -> operation { owner.select(id).join(); owner.deleteCurrentSession(id).join() } },
        moreSessions = { owner.sessions.more() }, older = { owner.older() }, latest = { owner.latest() },
        olderReplies = { owner.olderReplies() }, continueSavedStep = { launchTask { owner.continueSavedStep() } },
        edit = composer::edit, removeImage = { id -> composer.images = composer.images.filterNot { it.localId == id }; composer.error = null },
        gallery = { if (!draftLocked()) gallery() }, camera = { if (!draftLocked()) camera() },
        send = { if (!locked() && state.sessionId != null) {
            val text = composer.input; val images = composer.images; val receipt = drafts.receipt(state.sessionId)
            composer.error = null; launchTask { owner.send(text, images, receipt, composer.documents.toList()) }
            requestNotifications()
        } }, stop = { owner.stop() }, plugins = onPlugins,
        settings = { settings.open(SettingsDestination.HOME) }, providers = { settings.open(SettingsDestination.PROVIDERS) },
        approvalSettings = { settings.open(SettingsDestination.SAFETY) },
        devicePermissions = { settings.open(SettingsDestination.DEVICE_PERMISSIONS) },
        personas = { settings.open(SettingsDestination.PERSONAS) },
        openExternalSession = onOpenExternalSession,
        balanced = { scope.launch { try { withContext(Dispatchers.IO) { host.approvalSettings.setMode(ApprovalMode.BALANCED) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = R.string.chat_operation_failed } } },
        selectModel = { if (!locked()) models.select(it) }, selectPersona = { if (!locked()) persona.select(it) },
        reloadPersona = persona::load,
        decide = { call, request, choice -> launchTask { owner.decide(call, request, choice) } },
        resolve = { call, request, choice -> owner.recover(call, request, choice) },
        recover = { token, action, window, confirmed -> launchTask { owner.recover(token, action, window, confirmed) } },
        input = { call, request, answer -> owner.respondInput(call, request, answer) },
        userImage = owner::userImage, generatedImage = owner::image,
        queue = { interrupt -> if (!draftLocked() && state.sessionId != null) {
            drafts.checkpoint()
            val text = composer.input; val images = composer.images.toList(); val documents = composer.documents.toList()
            val receipt = drafts.receipt(state.sessionId)
            launchTask { owner.controls.enqueue(state.sessionId, text, images, documents, receipt, interrupt) }
        } },
        cancelQueue = { state.queued?.let { owner.controls.cancel(it.sessionId, it.id) } },
        sendQueue = { state.queued?.let { launchTask { owner.controls.sendHeld(it.sessionId, it.id) } } },
        fork = { point, edited -> if (!locked()) launchTask { owner.controls.fork(point, edited) } },
        files = { if (!draftLocked()) files() }, removeDocument = { id -> if (!draftLocked()) { composer.removeDocument(id) } },
        renameSession = { id, title -> operation { owner.sessions.rename(id, title).join() } },
        selectGroup = { filter -> operation { owner.sessions.selectGroup(filter).join() } },
        createGroup = { name, id -> operation { owner.sessions.createGroup(name, id).join() } },
        renameGroup = { id, name -> operation { owner.sessions.renameGroup(id, name).join() } },
        deleteGroup = { id -> operation { owner.sessions.deleteGroup(id).join() } },
        assignSessionGroup = { id, group -> operation { owner.sessions.assignSessionGroup(id, group).join() } },
        pinSession = { id, pinned -> operation { owner.sessions.pin(id, pinned).join() } },
        exportSession = exportSession, searchSessions = { owner.sessions.search(it) },
        appendSpeech = { words ->
            val id = state.sessionId
            if (id != null && !draftLocked() && id == owner.state.value.sessionId && drafts.isLiveDraft(id, composer)) {
                val result = io.github.bytejuno.thetacore.voice.appendDictation(composer.input, words)
                if (result.length <= 32_000) composer.edit(result) else composer.error = R.string.voice_draft_full
            }
        })
    var autoStartVoiceToken by remember { mutableIntStateOf(0) }
    val latestOnWakeupConsumed by rememberUpdatedState(onWakeupConsumed)
    LaunchedEffect(wakeupRequest?.id, state.sessionId, state.loading) {
        val request = wakeupRequest ?: return@LaunchedEffect
        val id = state.sessionId ?: return@LaunchedEffect
        if (state.loading) return@LaunchedEffect
        val initialText = request.initialText
        var sent = false
        if (!initialText.isNullOrBlank()) {
            if (request.autoSend && !locked()) {
                val receipt = drafts.receipt(id)
                composer.error = null
                launchTask { owner.send(initialText, emptyList(), receipt, emptyList()) }
                requestNotifications()
                sent = true
            } else if (!draftLocked()) {
                composer.edit(initialText)
            }
        }
        if (request.autoStartVoice && !sent) {
            autoStartVoiceToken = request.id
        }
        latestOnWakeupConsumed()
    }
    val destination = settings.navigation.current
    val chatVisible = destination == null && io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive.current
    ChatSessionNavigation(owner, state.sessionId, chatVisible)
    CompositionLocalProvider(LocalToolInputDrafts provides toolInputDrafts) {
        io.github.bytejuno.thetacore.voice.ChatVoicePlayback(state, chatVisible) {
            SettingsRouteMotion(settings.navigation) { page ->
                if (page == null && quick != null) io.github.bytejuno.thetacore.entry.QuickEntrySurface(snapshot, actions, quick, autoStartVoiceToken)
                else if (page == null) DefaultChatSurface(snapshot, actions, autoStartVoiceToken)
                else SettingsScreen(host, page, settings::open, ::backSettings, !locked(), onPluginsData ?: onPlugins)
            }
        }
    }
    val strings = uiStrings()
    error?.let {
        io.github.bytejuno.thetacore.ui.theme.ThetaDialog(
            onDismissRequest = { error = null },
            confirmLabel = strings.get(R.string.chat_close),
            onConfirm = { error = null },
            dismissLabel = null,
            onDismiss = null,
        ) { Text(strings.get(it)) }
    }
}

internal fun backFromSettings(
    settings: SettingsNavigator,
    onProvidersClosed: () -> Unit,
    onChatReturned: () -> Unit,
) {
    val previous = settings.navigation.current
    settings.back()
    // Provider edits can invalidate checkpoint settings; other pages must not replace the reading page.
    if (previous == SettingsDestination.PROVIDERS) onProvidersClosed()
    if (settings.navigation.current == null) onChatReturned()
}
