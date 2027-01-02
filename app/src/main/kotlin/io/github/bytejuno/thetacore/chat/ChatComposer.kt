package io.github.bytejuno.thetacore.chat

import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import io.github.bytejuno.thetacore.ui.theme.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.provider.ChatModelAccess
import io.github.bytejuno.thetacore.provider.quickRoute
import io.github.bytejuno.thetacore.provider.chatModelAccess
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Camera
import top.yukonga.miuix.kmp.icon.symbol.File
import top.yukonga.miuix.kmp.icon.symbol.Menu
import top.yukonga.miuix.kmp.icon.symbol.Mic
import top.yukonga.miuix.kmp.icon.symbol.Photos
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

private val composerButtonSize = 40.dp

internal data class ChatComposerAvailability(val edit: Boolean, val attach: Boolean, val send: Boolean, val stop: Boolean)

internal fun chatComposerAvailability(state: ChatState, savingModel: Boolean, draft: ChatComposerDraft): ChatComposerAvailability {
    return chatComposerAvailability(state, savingModel, ChatDraftSnapshot(draft.input, draft.images, draft.error,
        draft.documents, draft.importing, draft.review != null))
}
internal fun ChatState.canEditComposer() = !loading && !queueLocksDraft() && (!pending || active) &&
    recovery?.identity?.unattended != true

internal fun chatComposerAvailability(state: ChatState, savingModel: Boolean, draft: ChatDraftSnapshot): ChatComposerAvailability {
    val edit = state.canEditComposer() && !savingModel && !draft.importing && !draft.reviewing
    return ChatComposerAvailability(edit, edit && (draft.images.size < MAX_USER_IMAGES_PER_MESSAGE || draft.documents.size < io.github.bytejuno.thetacore.agent.ledger.DocumentLimits.PER_MESSAGE),
        edit && !state.active && state.queued == null && state.sessionId != null &&
            (draft.text.isNotBlank() || draft.images.isNotEmpty() || draft.documents.isNotEmpty()), state.active || state.pending)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun ChatComposerContent(
    compact: Boolean,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    autoStartVoiceToken: Int = 0,
    layered: Boolean = false,
    openModel: (() -> Unit)? = null,
    quickScreenAction: (@Composable () -> Unit)? = null,
    quickHint: String? = null,
    quickFocus: FocusRequester? = null,
) {
    val strings = uiStrings()
    val tokens = io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    val state = snapshot.chat
    val draft = snapshot.draft
    // Keep selection in the UI projection so an @ reference can be completed in the
    // middle of a sentence without treating the tail as part of the search query.
    var editing by remember(state.sessionId) { mutableStateOf(TextFieldValue()) }
    val field = if (editing.text == draft.text) editing
        else TextFieldValue(draft.text, TextRange(draft.text.length))
    if (editing != field) SideEffect { editing = field }
    val remote = snapshot.remote
    val available = remote?.availability ?: chatComposerAvailability(state, snapshot.models.saving || snapshot.persona.busy, draft)
    val edit = available.edit
    val screenTask = snapshot.screenTask
    val inputFocus = remember { FocusRequester() }
    val commands = if (remote != null) ComposerCommands(
        visible = false, intercept = false, canSubmit = false,
        trigger = {}, submit = {}, onKey = { false }, panel = {},
    ) else rememberComposerCommands(snapshot, actions, openModel, quickFocus == null, edit, compact)
    val mention = remember(field.text, field.selection) {
        referenceToken(field.text, field.selection.start, field.selection.end)
    }
    var dismissed by remember(state.sessionId, actions.referenceSource, mention) { mutableStateOf(false) }
    val showReferences = remote == null && edit && actions.referenceSource != null && actions.addReference != null &&
        mention != null && !dismissed && !commands.visible && !commands.intercept
    val goalPause = quickFocus == null && state.active && state.goalRound != null &&
        state.chatGoal?.phase == io.github.bytejuno.thetacore.agent.run.GoalPhase.ACTIVE &&
        actions.pauseGoalRun != null && actions.saveGoal != null
    val stop = available.stop && screenTask == null && !goalPause && !commands.intercept
    val followUp = remote == null && !commands.intercept && (state.active || state.queued != null) && !state.queueLocksDraft() &&
        (draft.text.isNotBlank() || draft.images.isNotEmpty() || draft.documents.isNotEmpty())
    val send = if (commands.intercept) commands.canSubmit else available.send && (remote != null || !snapshot.models.loading)
    val commandEntry = remote == null && layered && quickFocus == null && state.sessionId != null && state.archivedTask == null
    // The command picker is still useful when both attachment quotas are full.
    val canOpenTools = available.attach || (commandEntry && edit)
    var attachments by remember(state.sessionId) { mutableStateOf(false) }
    LaunchedEffect(canOpenTools) { if (!canOpenTools) attachments = false }
    val openCommands = {
        attachments = false
        if (commandEntry && edit) {
            inputFocus.requestFocus()
            commands.trigger()
        }
    }
    val composerTopInWindowPx = remember { mutableIntStateOf(0) }
    var manageQueue by androidx.compose.runtime.saveable.rememberSaveable(state.sessionId) { mutableStateOf(false) }
    if (manageQueue) {
        val route = if (snapshot.quickChoice != null) snapshot.models.catalog.quickRoute() else null
        FollowUpSheet(state, actions, route, canAdd = snapshot.quickChoice == null || route != null && !snapshot.models.saving) {
            manageQueue = false
        }
    }

    val showPendingBar = state.pending && !state.active && state.records.values.none { it.pending != null }
    val showUnattendedBar = !showPendingBar && !state.active && state.recovery?.identity?.unattended == true

    val speech = key(state.sessionId, state.acceptedMessages, edit) {
        io.github.bytejuno.thetacore.voice.rememberSpeechReview(
            edit && state.sessionId != null, draft.text, actions.speechEdits.append,
            // A remote provider exposes only a string, without a local draft version for safe undo.
            reviewCorrections = remote != null,
        )
    }
    val attachmentControl: @Composable () -> Unit = {
        val attachAnchor = rememberGlassPopupAnchor()
        val toolSize = if (quickFocus != null) composerButtonSize else 48.dp
        Box {
            if (!tokens.hyper) {
                ThetaIconButton(onClick = { attachments = true }, enabled = canOpenTools,
                    contentColor = colors.onSurface, modifier = Modifier.size(toolSize)) {
                    Icon(thetaIconPainter(R.drawable.ic_chat_attach), strings.get(R.string.chat_add_attachment), Modifier.size(24.dp))
                }
                ThetaAbovePopupMenu(
                    expanded = attachments && canOpenTools,
                    onDismissRequest = { attachments = false },
                    boundaryTopWindowPx = composerTopInWindowPx.intValue,
                ) {
                    ThetaMenuItem(
                        text = { Text(strings.get(R.string.chat_image_add_photo)) },
                        leadingIcon = { Icon(thetaIconPainter(R.drawable.ic_chat_gallery), null, Modifier.size(20.dp)) },
                        enabled = draft.images.size < MAX_USER_IMAGES_PER_MESSAGE,
                        onClick = { attachments = false; actions.gallery() },
                    )
                    actions.generatedGallery?.let { open ->
                        ThetaMenuItem(
                            text = { Text(strings.get(R.string.gallery_title)) },
                            leadingIcon = { Icon(thetaIconPainter(R.drawable.ic_chat_gallery), null, Modifier.size(20.dp)) },
                            enabled = available.attach,
                            onClick = { attachments = false; open() },
                        )
                    }
                    ThetaMenuItem(
                        text = { Text(strings.get(R.string.chat_image_take_photo)) },
                        leadingIcon = { Icon(thetaIconPainter(R.drawable.ic_chat_camera), null, Modifier.size(20.dp)) },
                        enabled = draft.images.size < MAX_USER_IMAGES_PER_MESSAGE,
                        onClick = { attachments = false; actions.camera() },
                    )
                    ThetaMenuItem(
                        text = { Text(strings.get(R.string.file_voice_choose)) },
                        leadingIcon = { Icon(thetaIconPainter(R.drawable.ic_voice_mic), null, Modifier.size(20.dp)) },
                        enabled = available.attach && speech.enabled,
                        onClick = { attachments = false; speech.pick() },
                    )
                    ThetaMenuItem(
                        text = { Text(strings.get(R.string.document_choose)) },
                        leadingIcon = { Icon(thetaIconPainter(R.drawable.ic_chat_file), null, Modifier.size(20.dp)) },
                        enabled = draft.documents.size < io.github.bytejuno.thetacore.agent.ledger.DocumentLimits.PER_MESSAGE,
                        onClick = { attachments = false; actions.files() },
                    )
                    if (commandEntry) ThetaMenuItem(
                        text = { Text(strings.get(R.string.chat_shell_commands)) },
                        leadingIcon = { Icon(thetaIconPainter(R.drawable.ic_step_keyboard), null, Modifier.size(20.dp)) },
                        onClick = openCommands,
                    )
                }
            } else {
                ThetaIconButton(
                    onClick = { attachments = true },
                    enabled = canOpenTools,
                    contentColor = colors.onSurfaceVariant,
                    modifier = Modifier.size(toolSize)
                        .glassPopupAnchor(attachAnchor, cornerRadius = toolSize / 2),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
                        contentDescription = strings.get(R.string.chat_add_attachment),
                        modifier = Modifier.size(22.dp).glassPopupAnchorContent(attachAnchor),
                    )
                }
                // Keep the popup mounted so it can morph back into the button.
                val photoVec = rememberThetaSymbolVector(MiuixIcons.Symbol.Photos)
                val cameraVec = rememberThetaSymbolVector(MiuixIcons.Symbol.Camera)
                val audioVec = rememberThetaSymbolVector(MiuixIcons.Symbol.Mic)
                val fileVec = rememberThetaSymbolVector(MiuixIcons.Symbol.File)
                val commandsVec = rememberThetaSymbolVector(MiuixIcons.Symbol.Menu)
                val popupVisuals = thetaOpaquePopupVisuals(colors, colors.surface.luminance() < 0.5f)
                val aboveSizing = remember { GlassPopupSizing(safeMargin = 8.dp) }
                ThetaOverlayLayerAbove(composerTopInWindowPx.intValue) {
                    GlassTransformPopup(
                        show = attachments && canOpenTools,
                        onDismissRequest = { attachments = false },
                        anchor = attachAnchor,
                        backdrop = null,
                        sizing = aboveSizing,
                        horizontalAlignment = Alignment.Start,
                        visuals = popupVisuals,
                        gap = 0.dp,
                        anchorContent = {
                            Icon(
                                painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                                tint = colors.onSurfaceVariant,
                            )
                        },
                    ) {
                        GlassPopupItem(
                            text = strings.get(R.string.chat_image_add_photo),
                            icon = photoVec,
                            enabled = draft.images.size < MAX_USER_IMAGES_PER_MESSAGE,
                            onClick = { attachments = false; actions.gallery() },
                        )
                        actions.generatedGallery?.let { open ->
                            GlassPopupItem(
                                text = strings.get(R.string.gallery_title),
                                icon = photoVec,
                                enabled = available.attach,
                                onClick = { attachments = false; open() },
                            )
                        }
                        GlassPopupItem(
                            text = strings.get(R.string.chat_image_take_photo),
                            icon = cameraVec,
                            enabled = draft.images.size < MAX_USER_IMAGES_PER_MESSAGE,
                            onClick = { attachments = false; actions.camera() },
                        )
                        GlassPopupItem(
                            text = strings.get(R.string.file_voice_choose),
                            icon = audioVec,
                            enabled = available.attach && speech.enabled,
                            onClick = { attachments = false; speech.pick() },
                        )
                        GlassPopupItem(
                            text = strings.get(R.string.document_choose),
                            icon = fileVec,
                            enabled = draft.documents.size < io.github.bytejuno.thetacore.agent.ledger.DocumentLimits.PER_MESSAGE,
                            onClick = { attachments = false; actions.files() },
                        )
                        if (commandEntry) GlassPopupItem(
                            text = strings.get(R.string.chat_shell_commands),
                            icon = commandsVec,
                            onClick = openCommands,
                        )
                    }
                }
            }
        }
    }

    val modelAccess = remember(snapshot.models.catalog) { snapshot.models.catalog.chatModelAccess() }
    val submit = {
        val localCommand = draft.images.isEmpty() && draft.documents.isEmpty() &&
            parseSlashInvocation(draft.text, snapshot.slashCommands) != null
        when {
            commands.intercept -> commands.submit()
            remote != null || openModel == null || localCommand || modelAccess == ChatModelAccess.READY -> {
                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                focus.clearFocus()
                actions.send()
            }
            modelAccess == ChatModelAccess.CHOOSE -> openModel()
            else -> actions.providers()
        }
    }
    val sendControl: @Composable () -> Unit = {
        if (!followUp || stop) AnimatedContent(stop, transitionSpec = { thetaControlMorph(tokens.uiStyle) }) { stopping ->
            ThetaMotionTarget(stopping == stop) {
                if (stopping) {
                    val stopSource = remember { MutableInteractionSource() }
                    val stopLabel = strings.get(R.string.chat_stop)
                    Box(
                        modifier = Modifier.size(48.dp)
                            .thetaPress(stop, stopSource)
                            .clip(CircleShape)
                            .clickable(
                                enabled = stop,
                                role = Role.Button,
                                interactionSource = stopSource,
                                indication = null,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                    actions.stop()
                                },
                            )
                            .semantics {
                                contentDescription = stopLabel
                                if (!stop) disabled()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier.size(32.dp).background(colors.onSurface, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.ic_chat_stop), null, Modifier.size(16.dp), tint = colors.surface)
                        }
                    }
                } else {
                    val sendSource = remember { MutableInteractionSource() }
                    val isDark = colors.surface.luminance() < 0.5f
                    val sendBg by animateColorAsState(
                        if (send) colors.primary else colors.onSurface.copy(alpha = if (isDark) 0.10f else 0.06f),
                        tween(160),
                    )
                    val sendTint by animateColorAsState(
                        if (send) colors.onPrimary else colors.onSurfaceVariant.copy(alpha = 0.38f),
                        tween(160),
                    )
                    val sendLabel = strings.get(R.string.chat_send)
                    Box(
                        modifier = Modifier.size(48.dp)
                            .thetaPress(send, sendSource)
                            .clip(CircleShape)
                            .clickable(
                                enabled = send,
                                role = Role.Button,
                                interactionSource = sendSource,
                                indication = null,
                                onClick = submit,
                            )
                            .semantics {
                                contentDescription = sendLabel
                                if (!send) disabled()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier.size(32.dp).background(sendBg, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(thetaIconPainter(R.drawable.ic_composer_up), null, Modifier.size(19.dp), tint = sendTint)
                        }
                    }
                }
            }
        }
        if (followUp) {
            key(state.sessionId, state.executionId, state.queued?.id) {
                ComposerFollowUpButton(snapshot, actions, edit, composerTopInWindowPx.intValue)
            }
        }
    }

    Column(
        Modifier
            .onGloballyPositioned { composerTopInWindowPx.intValue = it.positionInWindow().y.roundToInt() }
            .padding(horizontal = if (quickFocus != null) 5.dp else 8.dp)
            .padding(top = if (compact) 4.dp else 8.dp, bottom = 4.dp),
    ) {
            screenTask?.let { ComposerScreenProgress(it, actions, composerTopInWindowPx.intValue) }
            if (remote == null) io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayChatStatus(state.executionId, compact = compact)
            ThetaExpandable(state.queued != null, Modifier.weight(1f, fill = false)) {
                Column(Modifier.heightIn(max = if (compact) 120.dp else 240.dp)
                    .verticalScroll(rememberScrollState())) { ChatQueueStatus(snapshot, actions) { manageQueue = true } }
            }
            ThetaExpandable(draft.images.isNotEmpty() || draft.documents.isNotEmpty() || draft.importing,
                Modifier.weight(1f, fill = false)) {
                // Reserve the input row first; attachment previews scroll within the remaining space.
                Column(Modifier.heightIn(max = if (compact) 120.dp else 240.dp)
                    .verticalScroll(rememberScrollState())) {
                    if (draft.images.isNotEmpty()) LazyRow(Modifier.fillMaxWidth().padding(bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
                        items(draft.images, key = { it.localId }) { image ->
                            PendingImagePreview(image, edit, compact = true, onRemove = { actions.removeImage(image.localId) })
                        }
                    }
                    DocumentDraftPreview(draft, edit, actions.removeDocument)
                }
            }
            if (showPendingBar) {
                ComposerBannerCard(
                    accent = colors.primary,
                    message = strings.get(
                        if (state.pendingUnattended) R.string.chat_unattended_banner
                        else R.string.chat_pending_step_banner,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    if (state.pendingUnattended) {
                        ComposerBannerPillButton(
                            label = strings.get(R.string.chat_unattended_new_chat),
                            primary = true,
                            onClick = actions.newSession,
                        )
                    } else {
                        ComposerBannerPillButton(
                            label = strings.get(R.string.chat_finish_saved),
                            primary = true,
                            onClick = actions.continueSavedStep,
                        )
                        ComposerBannerPillButton(
                            label = strings.get(R.string.chat_pending_step_stop),
                            primary = false,
                            destructive = true,
                            onClick = actions.stop,
                        )
                    }
                }
            } else if (showUnattendedBar) {
                ComposerBannerCard(
                    accent = colors.onSurfaceVariant,
                    message = strings.get(R.string.chat_unattended_banner),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    ComposerBannerPillButton(
                        label = strings.get(R.string.chat_unattended_new_chat),
                        primary = true,
                        onClick = actions.newSession,
                    )
                }
            }
            val dictation = key(state.sessionId) {
                io.github.bytejuno.thetacore.voice.rememberDictation(speech.recognized, actions.prepareAssistantSpeech)
            }
            LaunchedEffect(dictation, edit) {
                if (!edit) dictation.close()
            }
            var lastAcceptedForDictation by remember(dictation) { mutableLongStateOf(state.acceptedMessages) }
            LaunchedEffect(dictation, state.acceptedMessages) {
                if (state.acceptedMessages != lastAcceptedForDictation) {
                    lastAcceptedForDictation = state.acceptedMessages
                    dictation.close()
                }
            }
            var consumedAutoVoiceToken by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
            val composerContext = androidx.compose.ui.platform.LocalContext.current
            LaunchedEffect(autoStartVoiceToken, dictation, edit, state.sessionId) {
                if (autoStartVoiceToken > consumedAutoVoiceToken && edit && state.sessionId != null) {
                    consumedAutoVoiceToken = autoStartVoiceToken
                    if (composerContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED && !dictation.listening
                    ) {
                        dictation.start(true)
                    }
                }
            }
            io.github.bytejuno.thetacore.voice.ChatVoiceFeedback(dictation)
            if (edit && !dictation.listening && speech.enabled) actions.speechEdits.restore?.let { restore ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.get(R.string.dictation_proofread_done), modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    ThetaTextButton(onClick = restore) { Text(strings.get(R.string.file_voice_restore)) }
                }
            }
            snapshot.pluginNotice?.let { noticeText ->
                ComposerPanel(
                    corner = 14.dp,
                    color = colors.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            noticeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        ThetaSheetNavigation(actions.dismissPluginNotice, label = strings.get(R.string.chat_close))
                    }
                }
            }
            if (showReferences) {
                Box(Modifier.weight(1f, fill = false)) {
                    ReferenceSuggestions(draft, actions.referenceSource, compact, mention, dismiss = { dismissed = true }) { selection, document ->
                        if (editing.text == selection.expected && editing.selection == TextRange(selection.token.end)) {
                            actions.addReference(selection, document)?.let { remaining ->
                                editing = TextFieldValue(remaining, TextRange(selection.token.start))
                            }
                        }
                    }
                }
            }
            commands.panel(Modifier.fillMaxWidth().weight(1f, fill = false).padding(bottom = 4.dp))
            val actionContext = remember(snapshot.composerActions.isEmpty(), snapshot, actions) {
                if (snapshot.composerActions.isEmpty()) null else buildComposerActionContext(snapshot, actions)
            }
            val visiblePluginActions = remember(snapshot.composerActions, actionContext) {
                if (actionContext == null) emptyList() else visibleComposerActions(snapshot.composerActions, actionContext)
            }
            if (visiblePluginActions.isNotEmpty() && actionContext != null) {
                LazyRow(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp)
                        .semantics { contentDescription = strings.get(R.string.sdk_v2_composer_actions_cd) },
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visiblePluginActions, key = { it.key }) { bound ->
                        val pluginAction = bound.action
                        ThetaActionChip(
                            onClick = { runCatching { pluginAction.onClick(actionContext) } },
                            leadingIcon = { pluginAction.Icon() },
                        ) { Text(pluginAction.label) }
                    }
                }
            }
            // Keep the editor mounted when IME insets switch between compact and full layouts.
            Column(Modifier.fillMaxWidth()) input@{
                val inputStyle = MaterialTheme.typography.bodyLarge.copy(
                    lineHeight = 22.sp,
                    lineHeightStyle = EditorialLineHeightStyle,
                )
                val prediction = snapshot.prediction?.takeIf {
                    edit && quickFocus == null && remote == null && !commands.visible && !dictation.listening &&
                        !attachments && !manageQueue && draft.text.isEmpty() && draft.images.isEmpty() && draft.documents.isEmpty()
                }
                val editor: @Composable (Modifier) -> Unit = { modifier ->
                    key(state.sessionId) {
                        val acceptLabel = strings.get(R.string.prediction_accept)
                        val accept by rememberUpdatedState {
                            if (prediction != null && editing.text.isEmpty() && field.composition == null &&
                                actions.acceptPrediction(prediction)) {
                                editing = TextFieldValue(prediction.text, TextRange(prediction.text.length))
                                true
                            } else false
                        }
                        val predictionAlpha by animateFloatAsState(if (prediction == null) 0f else 1f)
                        val suggestionMenu = if (prediction == null) Modifier else Modifier
                            .appendTextContextMenuComponents {
                                item(R.string.prediction_accept, acceptLabel) { close(); accept() }
                            }.semantics { customActions = listOf(CustomAccessibilityAction(acceptLabel, accept)) }
                        // Keep IME composition and the selection while typing. A programmatic
                        // replacement (slash, skill, recalled draft) starts at its end.
                        BasicTextField(
                            value = field,
                            onValueChange = { next ->
                                if (next.text.singleOrNull() == ' ' && next.composition == null && accept()) return@BasicTextField
                                val changed = next.text != editing.text
                                editing = next
                                if (changed) actions.edit(next.text)
                            },
                            modifier = modifier.heightIn(min = 36.dp).focusRequester(inputFocus).then(suggestionMenu).onPreviewKeyEvent { event ->
                                if (event.key == Key.Spacebar && event.type == KeyEventType.KeyDown &&
                                    !event.isAltPressed && !event.isCtrlPressed && !event.isMetaPressed && !event.isShiftPressed &&
                                    field.composition == null && accept()) true
                                else if (showReferences && event.key == Key.Escape && event.type == KeyEventType.KeyDown) {
                                    dismissed = true
                                    true
                                } else commands.onKey(event)
                            },
                            enabled = edit,
                            cursorBrush = SolidColor(colors.primary),
                            textStyle = inputStyle.copy(color = colors.onSurface),
                            minLines = 1,
                            maxLines = if (quickFocus != null) 4 else if (compact) 2 else 6,
                            decorationBox = { innerTextField ->
                                Box(Modifier.padding(horizontal = if (quickFocus == null) 10.dp else 6.dp, vertical = 5.dp),
                                    contentAlignment = if (quickFocus == null) Alignment.TopStart else Alignment.CenterStart) {
                                    if (prediction != null) {
                                        Column(Modifier.fillMaxWidth().graphicsLayer { alpha = predictionAlpha }) {
                                            Text(prediction.text, style = inputStyle, color = colors.onSurfaceVariant.copy(alpha = 0.76f),
                                                maxLines = if (compact) 1 else 3, overflow = TextOverflow.Ellipsis)
                                            Text(strings.get(R.string.prediction_space), color = colors.primary,
                                                style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    } else if (draft.text.isEmpty()) Text(
                                        if (remote?.state?.readOnly == true) strings.get(R.string.remote_read_only)
                                        else if (remote != null) strings.get(R.string.chat_message)
                                        else if (state.active && edit) strings.get(R.string.chat_running_hint)
                                        else quickHint ?: strings.get(R.string.reading_input_hint),
                                        style = inputStyle, color = colors.onSurfaceVariant.copy(alpha = 0.82f),
                                        maxLines = if (quickFocus == null) 2 else 1, overflow = TextOverflow.Ellipsis)
                                    innerTextField()
                                }
                            },
                        )
                    }
                }
                val voicePref = io.github.bytejuno.thetacore.voice.voicePreference(io.github.bytejuno.thetacore.voice.voiceStore())
                val showVoice = voicePref?.enabled != false || dictation.listening
                val microphone: @Composable () -> Unit = {
                    key(dictation) { io.github.bytejuno.thetacore.voice.MicrophoneButton(dictation, edit && state.sessionId != null) }
                }
                if (quickFocus != null) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        attachmentControl()
                        quickScreenAction?.invoke()
                        editor(Modifier.weight(1f).focusRequester(quickFocus))
                        if (showVoice && !available.stop && (dictation.listening || (draft.text.isBlank() &&
                                draft.images.isEmpty() && draft.documents.isEmpty()))) microphone()
                        else sendControl()
                    }
                    return@input
                }
                editor(Modifier.fillMaxWidth())
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Only the label flexes. Attach, voice and send/stop never scroll out of reach.
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        if (remote == null) attachmentControl()
                        else RemoteShortcuts(remote)
                        if (openModel != null && (remote == null || remote.configure != null)) {
                            ComposerModelButton(snapshot, enabled = edit && (remote != null || (!available.stop && !snapshot.models.loading)),
                                onClick = openModel)
                        }
                    }
                    val effectiveStats = state.contextStats
                    val window = snapshot.contextWindow
                    val showUsage = state.compacting || (effectiveStats.contextTokens != null &&
                        (LocalOpenInspector.current == null || (effectiveStats.progress(window) ?: 0f) >= CONTEXT_WARNING_RATIO))
                    if (!compact && state.messages.isNotEmpty() && showUsage) {
                        ChatContextUsageButton(
                            state = state,
                            actions = actions,
                            stats = effectiveStats,
                            contextWindow = window,
                            compacting = state.compacting,
                            canCompact = state.canCompactContext,
                        )
                    }
                    if (showVoice && (!followUp || !stop || dictation.listening)) microphone()
                    sendControl()
                }
            }
        }
}

@Composable
private fun ComposerBannerCard(
    accent: Color,
    message: String,
    modifier: Modifier = Modifier,
    actions: @Composable FlowRowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val corner = thetaCorner(Corner.TILE)
    val bg = if (isDark) colors.surfaceContainerHigh.copy(alpha = 0.78f) else colors.surfaceContainerHighest.copy(alpha = 0.55f)
    val rim = colors.outlineVariant.copy(alpha = if (isDark) 0.20f else 0.24f)
    val inner: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.size(7.dp).background(accent, CircleShape))
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        lineHeightStyle = EditorialLineHeightStyle,
                    ),
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(
                modifier
                    .squircleSurface(color = bg, cornerRadius = corner)
                    .squircleBorder(0.5.dp, rim, cornerRadius = corner),
            ) { inner() }
        }
    } else {
        Surface(
            modifier = modifier,
            shape = thetaShape(Corner.TILE),
            color = bg,
            border = androidx.compose.foundation.BorderStroke(0.5.dp, rim),
        ) { inner() }
    }
}

@Composable
private fun ComposerBannerPillButton(
    label: String,
    primary: Boolean,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val corner = thetaCorner(Corner.CONTROL)
    val bg = when {
        primary -> colors.primary.copy(alpha = if (isDark) 0.22f else 0.12f)
        destructive -> colors.error.copy(alpha = if (isDark) 0.16f else 0.08f)
        else -> if (isDark) colors.surfaceContainerHighest else colors.surfaceContainerLowest
    }
    val fg = when {
        primary -> colors.primary
        destructive -> colors.error
        else -> colors.onSurface
    }
    val rim = when {
        primary -> colors.primary.copy(alpha = if (isDark) 0.30f else 0.20f)
        destructive -> colors.error.copy(alpha = if (isDark) 0.28f else 0.18f)
        else -> colors.outlineVariant.copy(alpha = if (isDark) 0.22f else 0.28f)
    }
    val labelContent: @Composable () -> Unit = {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                lineHeightStyle = EditorialLineHeightStyle,
            ),
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (tokens.hyper) {
        val source = remember { MutableInteractionSource() }
        WithSafeSquircle {
            Box(
                modifier = Modifier
                    .heightIn(min = 34.dp)
                    .thetaPress(true, source)
                    .squircleSurface(color = bg, cornerRadius = corner)
                    .squircleBorder(0.5.dp, rim, cornerRadius = corner)
                    .clickable(
                        role = Role.Button,
                        interactionSource = source,
                        indication = null,
                        onClick = onClick,
                    ),
                contentAlignment = Alignment.Center,
            ) { labelContent() }
        }
    } else {
        Surface(
            onClick = onClick,
            modifier = Modifier.heightIn(min = 34.dp),
            shape = thetaShape(Corner.CONTROL),
            color = bg,
            contentColor = fg,
            border = androidx.compose.foundation.BorderStroke(0.5.dp, rim),
        ) { Box(contentAlignment = Alignment.Center) { labelContent() } }
    }
}

@Composable
internal fun ComposerPanel(color: Color, corner: Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (LocalThetaThemeTokens.current.hyper) {
        WithSafeSquircle {
            Box(modifier.squircleSurface(color = color, cornerRadius = corner)) { content() }
        }
    } else Surface(modifier = modifier, shape = RoundedCornerShape(corner), color = color) { content() }
}
