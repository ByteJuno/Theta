package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayRuntime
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
    wakeupResumed: Boolean = true,
    onPluginsData: (() -> Unit)? = null,
    onDiscoverMagpie: (() -> Unit)? = null,
    onOpenPluginPage: ((io.github.bytejuno.thetacore.sdk.SettingsPage) -> Unit)? = null,
    remote: RemoteRoute? = null,
    gallery: () -> Unit, camera: () -> Unit, files: () -> Unit) {
    val owner = host.chat
    val requestNotifications = rememberChatNotificationRequest()
    val scope = rememberCoroutineScope()
    val persona = rememberChatPersonaSelection(host)
    val settings = rememberSettingsNavigator()
    val settingsSearch = rememberSaveable(SettingsDestination.HOME in settings.navigation.stack) { mutableStateOf(String()) }
    val toolInputDrafts = remember { ToolInputDrafts() }
    SideEffect { toolInputDrafts.retain(state.toolInputs.values.map { it.id }.toSet()) }
    var operating by remember { mutableStateOf(false) }
    var submittingReceipt by remember(state.sessionId) { mutableStateOf<ChatDraftReceipt?>(null) }
    var tailAnchorToken by remember(state.sessionId) { mutableLongStateOf(0L) }
    var conversationJump by remember { mutableStateOf<ConversationJump?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var pluginNotice by remember { mutableStateOf<String?>(null) }
    fun liveState() = quick?.assistantId?.let(owner.state.value::forAssistant) ?: owner.state.value
    fun firstAssistantMessage() = quick?.assistantId != null && state.sessionId != owner.state.value.sessionId
    fun rejected(label: Int) {
        scope.launch { if (drafts.isLiveDraft(state.sessionId, composer)) composer.error = label }
    }
    fun locked(): Boolean = liveState().let { it.active || it.pending || it.loading } ||
        operating || submittingReceipt != null || composer.importing || models.state.value.saving || persona.state.busy
    fun navigationLocked(): Boolean = liveState().loading ||
        operating || composer.importing || models.state.value.saving || persona.state.busy
    fun draftLocked(): Boolean = liveState().let { it.loading || it.queueLocksDraft() || (it.pending && !it.active) } ||
        operating || submittingReceipt != null || composer.importing || models.state.value.saving || persona.state.busy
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
    val screenChoice by host.screenChatModels.choice.collectAsState()
    val quickChoice = if (quick != null) host.quickChatModels.choice.collectAsState().value else null
    val route = if (quick != null) modelState.catalog.quickRoute() else null
    fun screenOverride(text: String) = screenChoice.forScreenTask(text, quick != null)
    LaunchedEffect(submittingReceipt, state.sessionId, composer.textVersion, composer.input, composer.images, composer.documents) {
        val active = submittingReceipt ?: return@LaunchedEffect
        if (active.sessionId != state.sessionId) {
            submittingReceipt = null
            return@LaunchedEffect
        }
        val textPending = composer.input.isNotEmpty() && active.clearsText(composer.textVersion)
        val imagesPending = composer.images.any { active.clearsImage(it.localId) }
        val docsPending = composer.documents.any { active.clearsDocument(it.id) }
        if (!textPending && !imagesPending && !docsPending) {
            submittingReceipt = null
        }
    }
    val activeSubmit = submittingReceipt?.takeIf { it.sessionId == state.sessionId }
    val projectedDraft = if (activeSubmit != null) {
        ChatDraftSnapshot(
            text = if (activeSubmit.clearsText(composer.textVersion)) "" else composer.input,
            images = activeSubmit.remaining(composer.images),
            error = composer.error,
            documents = composer.documents.filterNot { activeSubmit.clearsDocument(it.id) },
            importing = composer.importing,
            reviewing = composer.review != null,
        )
    } else {
        ChatDraftSnapshot(composer.input, composer.images.toList(), composer.error, composer.documents.toList(),
            composer.importing, reviewing = composer.review != null)
    }
    val routes = VirtualDisplayRuntime.controlRoutes
    val screenTargets by routes.active.collectAsState()
    val displayed = state.copy(loading = state.loading || operating)
    val snapshot = ChatUiSnapshot(displayed, modelState, approval,
        screenTask = displayed.screenTask(screenTargets),
        quickChoice = quickChoice,
        persona = persona.state, stream = stream,
        draft = projectedDraft,
        enabledPlugins = host.plugins.plugins.count { it.enabled } + host.plugins.dataInventory.count { it.state.enabled },
        externalSessionGroups = externalGroups,
        slashCommands = activeSlashCommands,
        messagePartRenderers = activePartRenderers,
        composerActions = activeComposerActions,
        recoveryMode = inRecoveryMode,
        pluginNotice = pluginNotice,
        liveReasoning = liveReasoning, conversationJump = conversationJump,
        tailAnchorToken = tailAnchorToken)
    fun liveComposer() = state.sessionId == liveState().sessionId && drafts.isLiveDraft(state.sessionId, composer)
    fun sendDirectText(rawText: String) {
        val id = state.sessionId ?: return
        if (!locked() && liveComposer() && composer.review == null && rawText.length <= COMPOSER_TEXT_LIMIT && rawText.isNotBlank()) {
            if (quick != null && route == null) { settings.open(SettingsDestination.PROVIDERS); return }
            tailAnchorToken++
            launchTask {
                if (firstAssistantMessage()) owner.sendAssistant(id, rawText, modelRoute = route, rejected = ::rejected)
                else owner.sendDirectText(id, rawText, route)
            }
            requestNotifications()
        }
    }
    fun executeSlashCommand(command: SlashCommand, args: String) {
        if (composer.review != null) return
        val session = state.sessionId ?: return
        val version = composer.textVersion
        fun current() = composer.review == null && drafts.isLiveDraft(session, composer) &&
            composer.matchesSlashInvocation(session, liveState().sessionId, version)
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
    fun sendComposer(allowSlash: Boolean) {
        if (composer.review != null) return
        if (!locked() && state.sessionId != null && liveComposer()) {
            val text = composer.input
            if (allowSlash && quick == null && parseComposerCommand(text)?.name != null) return
            val screenModel = if (allowSlash) screenOverride(text) else null
            val useScreenModel = screenModel != null
            val sendRoute = if (screenModel != null) screenModel.catalog(modelState.catalog).quickRoute() else route
            val slash = if (allowSlash && !useScreenModel && composer.images.isEmpty() && composer.documents.isEmpty()) {
                parseSlashInvocation(text, activeSlashCommands)
            } else null
            if (useScreenModel && sendRoute == null) {
                rejected(R.string.screen_fast_model_missing)
            } else if (slash != null) {
                executeSlashCommand(slash.command, slash.args)
            } else if (!useScreenModel && modelState.catalog.chatModelAccess() != ChatModelAccess.READY) {
                settings.open(SettingsDestination.PROVIDERS)
            } else {
                val images = composer.images
                val pendingSend = drafts.receiptForSend(state.sessionId)
                val documents = composer.documents.toList()
                submittingReceipt = pendingSend.receipt
                tailAnchorToken++
                composer.error = null
                var sendJob: Job? = null
                launchTask {
                    sendJob = if (firstAssistantMessage()) owner.sendAssistant(state.sessionId, text, images,
                        pendingSend.receipt, documents, sendRoute, pendingSend.pendingFlush, ::rejected)
                    else owner.send(text, images, pendingSend.receipt, documents, sendRoute, beforeSend = pendingSend.pendingFlush)
                }
                if (sendJob != null) {
                    val job = sendJob!!
                    scope.launch {
                        job.join()
                        if (submittingReceipt === pendingSend.receipt &&
                            owner.state.value.acceptedDraft !== pendingSend.receipt
                        ) {
                            submittingReceipt = null
                        }
                    }
                } else {
                    submittingReceipt = null
                }
                requestNotifications()
            }
        }
    }
    val currentQuick by rememberUpdatedState(quick)
    fun prepareAssistantSpeech(): ((String) -> Boolean)? {
        val id = quick?.assistantId ?: return null
        val target = route ?: return null
        val version = composer.textVersion
        val accepted = state.acceptedMessages
        fun ready(): Boolean {
            val controls = currentQuick ?: return false
            val model = models.state.value
            val live = liveState()
            return controls.assistantId == id && !controls.capturing && !controls.receiving && controls.retry == null &&
                settings.navigation.current == null && !locked() && liveComposer() &&
                !model.loading && model.catalog.quickRoute() == target &&
                model.catalog.chatModelAccess() == ChatModelAccess.READY &&
                canDeliverAssistantSpeech(id, accepted, version, live, composer)
        }
        if (!ready()) return null
        return { text ->
            if (text.isBlank() || text.length > 32_000 || !ready()) false else {
                // Use the regular draft receipt so a rejected submission keeps the transcript for editing.
                composer.edit(text)
                sendComposer(allowSlash = false)
                true
            }
        }
    }
    val referenceOwner = state.referenceOwner(inRecoveryMode)
    val references = remember(host, referenceOwner) {
        referenceOwner?.let { ReferenceSource(host, it.session, it.directory, it.characterId != null) }
    }
    val actions = ChatUiActions(
        newSession = { navOperation { owner.newSession().join() } },
        selectSession = { id -> navOperation { owner.select(id).join() } },
        taskArchive = owner::taskArchivePage,
        promoteArchivedSession = { id -> navOperation { owner.promoteArchivedSession(id).join() } },
        followUpArchivedSession = { id -> navOperation { owner.followUpArchivedSession(id).join() } },
        deleteArchivedSession = { id -> navOperation { owner.deleteArchivedSession(id).join() } },
        deleteSession = { id -> navOperation { owner.deleteSession(id).join() } },
        deleteSessions = { ids -> navOperation { owner.deleteSessions(ids).join() } },
        pinSessions = { ids, pinned -> navOperation { owner.sessions.pinSessions(ids, pinned).join() } },
        moreSessions = { owner.sessions.more() }, older = { owner.older() }, latest = { owner.latest() },
        deleteReplies = { if (state.sessionId == owner.state.value.sessionId) owner.deleteReplies(it) },
        olderReplies = { owner.olderReplies() }, continueSavedStep = { tailAnchorToken++; launchTask { owner.continueSavedStep() } },
        edit = { text ->
            if (!composer.transferring && composer.review == null && liveComposer()) composer.edit(text)
        }, removeImage = { id -> if (!draftLocked() && liveComposer()) {
            composer.images = composer.images.filterNot { it.localId == id }; composer.error = null
        } },
        gallery = { if (!draftLocked() && liveComposer()) gallery() }, camera = { if (!draftLocked() && liveComposer()) camera() },
        send = { sendComposer(allowSlash = true) }, stop = { owner.stop(expectedExecutionId = state.executionId) }, plugins = onPlugins,
        screenAction = { request, action ->
            if (!operating && liveComposer() && !host.chatTaskPresence.isWaitingForUser(request.executionId)) {
                request.perform(action, liveState(), routes) { owner.stop(expectedExecutionId = it) }
            }
        },
        settings = { settings.open(SettingsDestination.HOME) }, providers = { settings.open(SettingsDestination.PROVIDERS) },
        devicePermissions = { settings.open(SettingsDestination.DEVICE_PERMISSIONS) },
        personas = { settings.open(SettingsDestination.PERSONAS) },
        characters = { if (!navigationLocked()) settings.open(SettingsDestination.CHARACTERS) },
        saveStory = owner::saveStory,
        automation = { settings.open(SettingsDestination.AUTOMATION) },
        workspace = { settings.open(SettingsDestination.WORKSPACE) },
        openTerminal = { settings.open(SettingsDestination.TERMINAL) },
        openSkills = { settings.open(SettingsDestination.SKILLS) },
        openBrowser = if (quick != null || inRecoveryMode) null else { {
            if (!navigationLocked()) io.github.bytejuno.thetacore.browser.BrowserRuntime.get(host).controller.openTakeoverFromStage()
        } },
        commandCurrent = { text ->
            val live = liveState()
            !draftLocked() && liveComposer() && composer.review == null && composer.input == text && live.executionId == state.executionId &&
                live.active == state.active && live.chatGoal == state.chatGoal && live.interruptedGoal == state.interruptedGoal
        },
        acceptPrediction = { offer ->
            if (!draftLocked() && liveComposer() && settings.navigation.current == null &&
                offer.isCurrent(host.inputPredictions.preferences.value, snapshot.copy(chat = liveState(), models = models.state.value,
                    draft = ChatDraftSnapshot(composer.input, composer.images, null, composer.documents,
                        composer.importing, composer.review != null)))) {
                composer.edit(offer.text)
                true
            } else false
        },
        resumeGoalRun = state.chatGoal?.takeIf { it.phase == GoalPhase.PAUSED &&
            it.reviewCandidate.isBlank() && state.sessionId != null && quick == null }?.let { goal -> {
            if (liveComposer() && !locked() && liveState().chatGoal == goal) {
                val next = goal.copy(phase = GoalPhase.ACTIVE)
                tailAnchorToken++
                launchTask { owner.saveGoal(requireNotNull(state.sessionId), goal, next, runAfterSave = true) }
                requestNotifications()
            }
        } },
        pauseGoalRun = state.executionId?.takeIf { state.goalRound != null }?.let { execution -> {
            if (liveComposer()) owner.pauseGoalRun(execution)
            Unit
        } },
        saveCommandGoal = state.sessionId?.takeIf { quick == null }?.let { id -> { goal, run, consumedDraft ->
            if (liveComposer() && !locked() && liveState().chatGoal == state.chatGoal &&
                liveState().interruptedGoal == null && composer.input == projectedDraft.text) {
                val version = composer.textVersion
                fun persist() {
                    val job = owner.saveGoal(id, state.chatGoal, goal, runAfterSave = run)
                    if (consumedDraft != null) scope.launch {
                        job.join()
                        if (liveComposer() && version == composer.textVersion && liveState().chatGoal == goal &&
                            composer.input == consumedDraft) composer.edit("")
                    }
                }
                if (run) { tailAnchorToken++; launchTask { persist() }; requestNotifications() } else persist()
            }
        } },
        generatedGallery = { if (!navigationLocked()) settings.open(SettingsDestination.GALLERY) },
        memory = { settings.open(SettingsDestination.MEMORY) },
        openExternalSession = onOpenExternalSession,
        selectModel = { if (!locked()) models.select(it) }, selectPersona = { if (!locked()) persona.select(it) },
        followChatModel = if (quick == null) null else { { if (!locked()) models.select(null) } },
        reloadPersona = persona::load,
        decide = { call, request, choice -> launchTask { owner.decide(call, request, choice) } },
        resolve = { call, request, choice -> owner.recover(call, request, choice) },
        recover = { token, action, window, confirmed -> tailAnchorToken++; launchTask { owner.recover(token, action, window, confirmed) } },
        input = { call, request, answer -> owner.respondInput(call, request, answer) },
        userImage = owner::userImage, generatedImage = owner::image, screenFrame = owner::screenFrame,
        readWebResult = owner::readWebResult,
        subagentReports = remember(host, owner, settings) {
            fun canSend(session: String) = owner.state.value.let { current ->
                current.sessionId == session && !current.loading && !current.pendingUnattended &&
                    current.archivedTask == null && !current.showingOlder
            }
            SubagentReports(host.builtinSubagents::reports, owner::readSubagentResult,
                host.builtinSubagents::stop, host.builtinSubagents::board, host.builtinSubagents.preferences,
                settings = { settings.open(SettingsDestination.SUBAGENTS) },
                sendNote = { session, call, number, text ->
                    canSend(session) && host.builtinSubagents.offerNote(session, call, number, text)
                },
                sendLiveNote = { session, call, number, text ->
                    canSend(session) && host.builtinSubagents.offerLiveNote(session, call, number, text)
                })
        },
        readUsage = owner::readUsage,
        readSummary = owner::readSummary,
        searchHistory = owner::searchHistory,
        readMatch = owner::readMatch,
        readOutline = owner::readOutline,
        readOutlineTurn = owner::readOutlineTurn,
        referenceSource = references,
        addReference = { selection, document ->
            if (referenceOwner != null && referenceOwner == liveState().referenceOwner(
                    host.plugins.isSafeMode || host.crashRecovery.policy.skipCode) &&
                !draftLocked() && liveComposer() && !composer.importing &&
                composer.documents.size < io.github.bytejuno.thetacore.agent.ledger.DocumentLimits.PER_MESSAGE) {
                selection.removeFrom(composer.input)?.also { remaining ->
                    composer.documents = composer.documents + document
                    composer.edit(remaining)
                    composer.error = null
                }
            } else null
        },
        searchConversations = owner::searchConversations,
        openConversationMatch = { group, query, hit ->
            navOperation {
                try {
                    val page = owner.openConversationMatch(state.sessionId, group, hit)
                    conversationJump = ConversationJump(hit, page, query)
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { error = R.string.chat_drawer_match_changed }
            }
        },
        consumeConversationJump = { if (conversationJump === it) conversationJump = null },
        attachFromHistory = if (state.sessionId == null || operating ||
            !chatComposerAvailability(state, modelState.saving || persona.state.busy, composer).edit) null
        else { load ->
            if (!draftLocked() && liveComposer()) {
                scope.launch { composer.attachHistoryImage(::liveComposer, load) }
            }
        },
        queue = { interrupt -> if (!draftLocked() && composer.review == null && state.sessionId != null && liveComposer()) {
            val screenModel = screenOverride(composer.input)
            val queueRoute = if (screenModel != null) screenModel.catalog(modelState.catalog).quickRoute() else route
            if (screenModel != null && queueRoute == null) rejected(R.string.screen_fast_model_missing)
            else if (quick != null && route == null) settings.open(SettingsDestination.PROVIDERS)
            else {
                tailAnchorToken++
                launchTask { owner.moveQueueDraft(state, composer, interrupt = interrupt, modelRoute = queueRoute) }
            }
        } },
        recallEntry = { item, done -> owner.moveQueueDraft(state, composer, recall = item, done = done) },
        appendQueueEdit = { text ->
            val fits = composer.input.length + text.length + (if (composer.input.isEmpty()) 0 else 1) <= 32_000
            if (!fits || !liveComposer() || draftLocked()) false else {
                composer.appendDraftText(text)
                true
            }
        },
        reviseQueue = { request, done -> owner.controls.revise(request) { ok -> scope.launch { done(ok) } } },
        cancelQueue = { state.queued?.let { owner.controls.cancel(it.sessionId, it.id) } },
        sendQueue = { state.queued?.let { tailAnchorToken++; launchTask { owner.controls.sendHeld(it.sessionId, it.id) } } },
        pauseQueue = { state.queued?.let { owner.controls.pause(it.sessionId, it.id) } },
        resumeQueue = { state.queued?.let { tailAnchorToken++; launchTask { owner.controls.sendHeld(it.sessionId, it.id, state.pendingMessages()) } } },
        steerQueue = { state.queued?.let { tailAnchorToken++; launchTask { owner.controls.steer(it.sessionId, it.id, state.executionId) } } },
        recallQueue = {
            state.queued?.let { item ->
                owner.controls.cancel(item.sessionId, item.id)
                val merged = mergeRecalledQueueText(item.text, composer.input)
                if (merged != composer.input && merged.length <= 32_000) composer.edit(merged)
            }
        },
        compactContext = {
            val session = state.sessionId
            if (!locked() && !state.compacting && session != null) {
                launchTask { owner.compactContext(session) }
            }
        },
        selectReasoningLevel = { level ->
            val ref = modelState.catalog.bindings.activeChatModelRef
            if (ref != null && !locked()) models.updateReasoningLevel(ref, level)
        },
        applyDetectedContextWindow = { tokens ->
            val ref = modelState.catalog.bindings.activeChatModelRef
            if (ref != null && !locked()) models.updateContextWindow(ref, tokens)
        },
        sendSuggestion = { prompt ->
            if (!locked() && state.sessionId != null && liveComposer() && composer.input.isBlank() &&
                composer.images.isEmpty() && composer.documents.isEmpty() &&
                models.state.value.catalog.chatModelAccess() == ChatModelAccess.READY) {
                sendDirectText(prompt)
            }
        },
        fork = { point, edited -> if (!locked()) launchTask { owner.controls.fork(point, edited) } },
        branchReply = { point ->
            if (!locked() && point.sessionId == liveState().sessionId) {
                navOperation { owner.controls.branchReply(point).join() }
            }
        },
        files = { if (!draftLocked() && liveComposer()) files() }, removeDocument = { id ->
            if (!draftLocked() && liveComposer()) composer.removeDocument(id)
        },
        renameSession = { id, title -> navOperation { owner.sessions.rename(id, title).join() } },
        selectGroup = { filter -> navOperation { owner.sessions.selectGroup(filter).join() } },
        createGroup = { name, ids -> navOperation { owner.sessions.createGroup(name, ids).join() } },
        renameGroup = { id, name -> navOperation { owner.sessions.renameGroup(id, name).join() } },
        saveProject = owner::saveProject,
        saveLesson = owner::saveLesson,
        openProjectFiles = { settings.openProject(SettingsDestination.WORKSPACE, it.workingDirectory) },
        openProjectTerminal = { settings.openProject(SettingsDestination.TERMINAL, it.workingDirectory) },
        deleteGroup = { id -> navOperation { owner.sessions.deleteGroup(id).join() } },
        assignSessionGroup = { ids, group -> navOperation { owner.sessions.assignSessionGroup(ids, group).join() } },
        pinSession = { id, pinned -> navOperation { owner.sessions.pin(id, pinned).join() } },
        exportSession = exportSession, searchSessions = { owner.sessions.search(it) },
        prepareAssistantSpeech = ::prepareAssistantSpeech,
        speechEdits = rememberSpeechEdits(composer, state.sessionId, state.acceptedMessages) {
            state.sessionId != null && !draftLocked() && liveComposer() && liveState().let {
                it.canEditComposer() && it.acceptedMessages == state.acceptedMessages
            }
        },
        runSlashCommand = ::executeSlashCommand,
        sendDirectText = ::sendDirectText,
        dismissPluginNotice = { pluginNotice = null },
        triggerWakeupNow = { watchId -> state.sessionId?.let { owner.triggerWakeupNow(it, watchId) } },
        cancelWakeup = { watchId -> state.sessionId?.let { owner.cancelWakeup(it, watchId) } },
        saveGoal = state.sessionId?.let { id -> { goal -> owner.saveGoal(id, state.chatGoal, goal); Unit } },
        runGoal = state.sessionId?.let { id -> { goal -> tailAnchorToken++; owner.runGoal(id, goal); Unit } },
        resolveGoal = state.sessionId?.let { id -> { point, resume ->
            if (resume) tailAnchorToken++
            owner.resolveGoalCheckpoint(id, point, resume)
            Unit
        } },
        holdTaskDelivery = { hold -> state.sessionId?.let { owner.holdTaskDelivery(it, hold) } })
    var autoStartVoiceToken by remember { mutableIntStateOf(0) }
    var drawerDismissToken by rememberSaveable { mutableIntStateOf(0) }
    val latestOnWakeupConsumed by rememberUpdatedState(onWakeupConsumed)
    val wakeupSession = remember(wakeupRequest?.id) { mutableStateOf<String?>(null) }
    val waitingForDraft = wakeupRequest != null && (!wakeupResumed || state.loading || operating || composer.importing ||
        state.queued != null || (state.pending && !state.active) || modelState.saving || persona.state.busy ||
        (wakeupRequest.autoSend && modelState.loading))
    LaunchedEffect(wakeupRequest?.id, state.sessionId, waitingForDraft, remote == null) {
        val request = wakeupRequest ?: return@LaunchedEffect
        if (remote != null) { remote.close(); return@LaunchedEffect }
        val session = state.sessionId ?: return@LaunchedEffect
        if (wakeupSession.value == null) wakeupSession.value = session
        if (session != wakeupSession.value) {
            drawerDismissToken++
            latestOnWakeupConsumed()
            return@LaunchedEffect
        }
        if (waitingForDraft || !liveComposer()) return@LaunchedEffect
        val sent = composer.acceptWakeupText(request.initialText.orEmpty(),
            request.autoSend && !locked() && models.state.value.catalog.chatModelAccess() == ChatModelAccess.READY,
            ::sendDirectText)
        if (request.autoStartVoice && !sent) {
            autoStartVoiceToken = request.id
        }
        drawerDismissToken++
        if (settings.navigation.current != null) settings.returnToChat()
        latestOnWakeupConsumed()
    }
    val destination = settings.navigation.current
    val chatVisible = remote == null && destination == null && io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive.current
    val prediction = if (quick == null && remote == null && activeCustomSurface == null)
        rememberInputPrediction(host.inputPredictions, snapshot, chatVisible) else null
    ChatSessionNavigation(owner, state.sessionId, chatVisible)
    CompositionLocalProvider(LocalToolInputDrafts provides toolInputDrafts,
        LocalUsagePricing provides host.usagePricing,
        LocalMemoryNoticeContent provides {
            io.github.bytejuno.thetacore.memory.MemoryNoticePill(host, state.sessionId) { settings.open(SettingsDestination.MEMORY) }
        }) {
        io.github.bytejuno.thetacore.voice.ChatVoicePlayback(state, chatVisible,
            allowAutomatic = remote == null && quick == null && activeCustomSurface == null) {
            SettingsRouteMotion(settings.navigation) { page ->
                if (page == null && quick != null) io.github.bytejuno.thetacore.entry.QuickEntrySurface(snapshot, actions, quick, autoStartVoiceToken)
                else if (page == null && remote != null) {
                    if (!inRecoveryMode && io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive.current) {
                        RemoteSessionPage(remote, snapshot, actions)
                    } else if (inRecoveryMode) LaunchedEffect(Unit) { remote.close() }
                }
                else if (page == null && activeCustomSurface != null) CustomChatSurfaceHost(
                    ownerPluginId = activeCustomSurface.first,
                    surface = activeCustomSurface.second,
                    snapshot = snapshot,
                    actions = actions,
                    recoveryMode = inRecoveryMode,
                    enterPluginPage = host.crashRecovery::enterPluginPage,
                    leavePluginPage = host.crashRecovery::leavePluginPage,
                )
                else if (page == null) androidx.compose.runtime.CompositionLocalProvider(
                    io.github.bytejuno.thetacore.browser.LocalBrowserController provides
                        io.github.bytejuno.thetacore.browser.BrowserRuntime.get(host).controller,
                ) {
                    DefaultChatSurface(snapshot.copy(prediction = prediction), actions, autoStartVoiceToken, drawerDismissToken)
                }
                else {
                    val settingsContent: @Composable () -> Unit = {
                        SettingsScreen(host, page, settings::open, ::backSettings, !locked(), onPluginsData ?: onPlugins,
                            onPluginsAll = onPlugins,
                            onDiscoverMagpie = onDiscoverMagpie,
                            onOpenPluginPage = onOpenPluginPage,
                            projectDirectory = settings.navigation.projectDirectory, search = settingsSearch,
                            directTerminal = settings.navigation.stack.firstOrNull() == SettingsDestination.TERMINAL,
                            onCharacterStarted = { drawerDismissToken++; settings.returnToChat(); persona.load() },
                            galleryActions = if (page == SettingsDestination.GALLERY && destination == page) {
                                val currentId = state.sessionId
                                GalleryActions(currentId, openSession = { source ->
                                    if (!navigationLocked()) {
                                        drawerDismissToken++
                                        settings.returnToChat()
                                        if (source != currentId) actions.selectSession(source)
                                    }
                                }, attach = actions.attachFromHistory?.let { attach ->
                                    { load ->
                                        if (!draftLocked() && liveComposer()) {
                                            attach(load)
                                            drawerDismissToken++
                                            settings.returnToChat()
                                        }
                                    }
                                }, reusePrompt = { prompt ->
                                    if (!draftLocked() && liveComposer()) {
                                        composer.appendDraftText(prompt)
                                        drawerDismissToken++
                                        settings.returnToChat()
                                    }
                                })
                            } else null)
                    }
                    if (quick != null) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens.current.canvas,
                        ) { settingsContent() }
                    } else settingsContent()
                }
            }
        }
    }
    if (chatVisible && state.sessionId != null && error == null) ComposerTextReviewSheet(composer) {
        liveComposer() && !draftLocked() && liveState().canEditComposer()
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

internal fun canDeliverAssistantSpeech(
    assistantId: String,
    accepted: Long,
    textVersion: String,
    live: ChatState,
    draft: ChatComposerDraft,
): Boolean = live.sessionId == assistantId && live.acceptedMessages == accepted &&
    !live.active && !live.pending && !live.loading && live.queued == null && live.recovery == null &&
    live.toolInputs.isEmpty() && live.checkpoint == null && !draft.importing &&
    draft.review == null && draft.textVersion == textVersion && draft.input.isEmpty() &&
    draft.images.isEmpty() && draft.documents.isEmpty()
