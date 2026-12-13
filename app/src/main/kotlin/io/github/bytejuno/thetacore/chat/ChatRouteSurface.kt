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
import io.github.bytejuno.thetacore.sdk.ChatSurface
import io.github.bytejuno.thetacore.sdk.ChatSurfaceState
import io.github.bytejuno.thetacore.sdk.SlashCommand
import io.github.bytejuno.thetacore.settings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@Composable
internal fun ChatRouteSurface(host: ThetaApplication, drafts: ChatComposerDrafts, state: ChatState,
    composer: ChatComposerDraft, stream: String, liveReasoning: String = "", models: ChatModelSelection, modelState: ModelSelectionState,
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
    var pluginNotice by remember { mutableStateOf<String?>(null) }
    fun locked(): Boolean = owner.state.value.let { it.active || it.pending || it.loading } ||
        operating || composer.importing || models.state.value.saving || persona.state.busy
    fun navigationLocked(): Boolean = owner.state.value.loading ||
        operating || composer.importing || models.state.value.saving || persona.state.busy
    fun draftLocked(): Boolean = owner.state.value.let { it.loading || it.queued != null || (it.pending && !it.active) } ||
        operating || composer.importing || models.state.value.saving || persona.state.busy
    val exportSession = rememberSessionExporter(host, ::navigationLocked)
    fun backSettings() = backFromSettings(settings, { owner.latest() }, persona::load)
    val recoveryPolicy = host.crashRecovery.policy
    val inRecoveryMode = host.plugins.isSafeMode || recoveryPolicy.skipCode
    val externalGroups = host.plugins.plugins.flatMap { it.externalSessionGroups }
    val activeSlashCommands = host.plugins.activeSlashCommands()
    val activePartRenderers = host.plugins.activeMessagePartRenderers()
    val activeComposerActions = host.plugins.activeComposerActions()
    val activeCustomSurface = resolveActiveChatSurface(
        surfaces = host.plugins.activeChatSurfaces(),
        recoveryPolicy = recoveryPolicy,
        safeMode = host.plugins.isSafeMode,
    )
    val snapshot = ChatUiSnapshot(state.copy(loading = state.loading || operating), modelState, approval,
        persona.state, stream, ChatDraftSnapshot(composer.input, composer.images.toList(), composer.error, composer.documents.toList(), composer.importing),
        host.plugins.plugins.count { it.enabled } + host.plugins.dataInventory.count { it.state.enabled },
        externalSessionGroups = externalGroups,
        slashCommands = activeSlashCommands,
        messagePartRenderers = activePartRenderers,
        composerActions = activeComposerActions,
        recoveryMode = inRecoveryMode,
        pluginNotice = pluginNotice,
        liveReasoning = liveReasoning)
    fun sendDirectText(rawText: String) {
        if (!locked() && state.sessionId != null && rawText.isNotBlank()) {
            composer.error = null
            launchTask { owner.sendPluginText(rawText) }
            requestNotifications()
        }
    }
    fun executeSlashCommand(command: SlashCommand, args: String) {
        val session = state.sessionId ?: return
        val version = composer.textVersion
        fun current() = drafts.isLiveDraft(session, composer) &&
            composer.matchesSlashInvocation(session, owner.state.value.sessionId, version)
        val currentDraft = composer.input
        val cmdCtx = createSlashCommandContext(
            sessionId = state.sessionId,
            currentDraft = currentDraft,
            setDraft = { text -> scope.launch(Dispatchers.Main.immediate) { if (current()) composer.edit(text) } },
            sendMessage = { text -> scope.launch(Dispatchers.Main.immediate) { if (current()) sendDirectText(text) } },
        )
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.Default) { command.execute(args, cmdCtx) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (current()) error = R.string.sdk_v2_slash_command_failed
                return@launch
            }
            completeSlashCommand(outcome, ::current, composer::edit, ::sendDirectText) { pluginNotice = it }
        }
    }
    fun navOperation(block: suspend () -> Unit) {
        if (navigationLocked()) return
        operating = true
        scope.launch { try { block() } finally { operating = false } }
    }
    val actions = ChatUiActions(
        newSession = { navOperation { owner.newSession().join() } },
        selectSession = { id -> navOperation { owner.select(id).join() } },
        deleteSession = { id -> navOperation { owner.deleteSession(id).join() } },
        moreSessions = { owner.sessions.more() }, older = { owner.older() }, latest = { owner.latest() },
        olderReplies = { owner.olderReplies() }, continueSavedStep = { launchTask { owner.continueSavedStep() } },
        edit = composer::edit, removeImage = { id -> composer.images = composer.images.filterNot { it.localId == id }; composer.error = null },
        gallery = { if (!draftLocked()) gallery() }, camera = { if (!draftLocked()) camera() },
        send = { if (!locked() && state.sessionId != null) {
            val text = composer.input
            val slash = if (composer.images.isEmpty() && composer.documents.isEmpty()) {
                parseSlashInvocation(text, activeSlashCommands)
            } else null
            if (slash != null) {
                executeSlashCommand(slash.command, slash.args)
            } else {
                val images = composer.images; val receipt = drafts.receipt(state.sessionId)
                composer.error = null; launchTask { owner.send(text, images, receipt, composer.documents.toList()) }
                requestNotifications()
            }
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
        insertInstruction = {
            val session = state.sessionId
            val token = state.executionId
            if (!draftLocked() && session != null && token != null && composer.images.isEmpty() &&
                composer.documents.isEmpty() && composer.input.isNotBlank()) {
                drafts.checkpoint()
                val receipt = drafts.receipt(session)
                val text = composer.input
                launchTask { owner.controls.enqueue(session, text, emptyList(), emptyList(), receipt,
                    interrupt = false, expectedExecution = token, insertAtBoundary = true) }
            }
        },
        cancelQueue = { state.queued?.let { owner.controls.cancel(it.sessionId, it.id) } },
        sendQueue = { state.queued?.let { launchTask { owner.controls.sendHeld(it.sessionId, it.id) } } },
        steerQueue = { state.queued?.let { launchTask { owner.controls.steer(it.sessionId, it.id) } } },
        recallQueue = {
            state.queued?.let { item ->
                owner.controls.cancel(item.sessionId, item.id)
                val merged = mergeRecalledQueueText(item.text, composer.input)
                if (merged != composer.input && merged.length <= 32_000) composer.edit(merged)
            }
        },
        compactContext = {
            if (!locked() && !state.compacting && state.sessionId != null) {
                launchTask { owner.compactContext() }
            }
        },
        selectReasoningLevel = { level ->
            val ref = modelState.catalog.bindings.activeChatModelRef
            if (ref != null && !locked()) models.updateReasoningLevel(ref, level)
        },
        sendSuggestion = { prompt ->
            if (!locked() && state.sessionId != null && modelState.catalog.bindings.activeChatModelRef != null) {
                sendDirectText(prompt)
            } else if (!draftLocked()) {
                composer.edit(prompt)
            }
        },
        fork = { point, edited -> if (!locked()) launchTask { owner.controls.fork(point, edited) } },
        files = { if (!draftLocked()) files() }, removeDocument = { id -> if (!draftLocked()) { composer.removeDocument(id) } },
        renameSession = { id, title -> navOperation { owner.sessions.rename(id, title).join() } },
        selectGroup = { filter -> navOperation { owner.sessions.selectGroup(filter).join() } },
        createGroup = { name, id -> navOperation { owner.sessions.createGroup(name, id).join() } },
        renameGroup = { id, name -> navOperation { owner.sessions.renameGroup(id, name).join() } },
        deleteGroup = { id -> navOperation { owner.sessions.deleteGroup(id).join() } },
        assignSessionGroup = { id, group -> navOperation { owner.sessions.assignSessionGroup(id, group).join() } },
        pinSession = { id, pinned -> navOperation { owner.sessions.pin(id, pinned).join() } },
        exportSession = exportSession, searchSessions = { owner.sessions.search(it) },
        appendSpeech = { words ->
            val id = state.sessionId
            if (id != null && !draftLocked() && id == owner.state.value.sessionId && drafts.isLiveDraft(id, composer)) {
                val result = io.github.bytejuno.thetacore.voice.appendDictation(composer.input, words)
                if (result.length <= 32_000) composer.edit(result) else composer.error = R.string.voice_draft_full
            }
        },
        runSlashCommand = ::executeSlashCommand,
        sendDirectText = ::sendDirectText,
        dismissPluginNotice = { pluginNotice = null })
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
    CompositionLocalProvider(LocalToolInputDrafts provides toolInputDrafts,
        LocalMemoryNoticeContent provides {
            io.github.bytejuno.thetacore.memory.MemoryNoticePill(host, state.sessionId) { settings.open(SettingsDestination.MEMORY) }
        }) {
        io.github.bytejuno.thetacore.voice.ChatVoicePlayback(state, chatVisible) {
            SettingsRouteMotion(settings.navigation) { page ->
                if (page == null && quick != null) io.github.bytejuno.thetacore.entry.QuickEntrySurface(snapshot, actions, quick, autoStartVoiceToken)
                else if (page == null && activeCustomSurface != null) CustomChatSurfaceHost(
                    ownerPluginId = activeCustomSurface.first,
                    surface = activeCustomSurface.second,
                    snapshot = snapshot,
                    actions = actions,
                    recoveryMode = inRecoveryMode,
                    enterPluginPage = host.crashRecovery::enterPluginPage,
                    leavePluginPage = host.crashRecovery::leavePluginPage,
                )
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

@Composable
internal fun CustomChatSurfaceHost(
    ownerPluginId: String,
    surface: ChatSurface,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    recoveryMode: Boolean,
    enterPluginPage: (String) -> Boolean,
    leavePluginPage: () -> Unit,
) {
    val admitted = remember(ownerPluginId, surface) { enterPluginPage(ownerPluginId) }
    DisposableEffect(ownerPluginId, surface) {
        onDispose { leavePluginPage() }
    }
    if (!admitted || recoveryMode) {
        DefaultChatSurface(snapshot, actions)
        return
    }
    val surfaceState = remember(surface) {
        MutableStateFlow(buildChatSurfaceState(snapshot, recoveryMode))
    }
    val surfaceStateFlow = remember(surfaceState) { surfaceState.asStateFlow() }
    val nextState = remember(snapshot, recoveryMode) {
        buildChatSurfaceState(snapshot, recoveryMode)
    }
    SideEffect {
        surfaceState.value = nextState
    }
    val callbacks = remember(actions) { buildChatSurfaceCallbacks(actions) }
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        surface.Content(surfaceStateFlow, callbacks)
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
