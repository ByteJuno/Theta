package io.github.bytejuno.thetacore.entry

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.Role as MessageRole
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.voice.Dictation
import io.github.bytejuno.thetacore.voice.LocalAssistantDictation
import io.github.bytejuno.thetacore.voice.geminiAccentBrush
import kotlin.math.roundToInt

internal data class QuickEntryControls(
    val expand: () -> Unit,
    val close: () -> Unit,
    val capture: () -> Unit,
    val capturing: Boolean,
    val message: Int? = null,
    val retry: (() -> Unit)? = null,
    val receiving: Boolean = false,
    val requestKeyboard: Boolean = true,
    val assistantId: String? = null,
)

// A restored share can already have a committed turn even if the in-process counter was reset.
internal fun QuickEntryControls.feedbackFor(chat: ChatState, initialCount: Long): QuickEntryControls? {
    val submitted = message == R.string.quick_share_ready && (chat.acceptedMessages > initialCount ||
        chat.messages.any { it.role == MessageRole.USER && it.taskEventId == null })
    if (submitted) return if (retry == null) null else copy(message = null)
    return takeIf { message != null || retry != null }
}

internal fun ChatState.hasAssistantWork() = active || pending || recovery != null || error != null ||
    records.values.any { it.pending != null } || toolInputs.isNotEmpty() || recoveries.isNotEmpty() ||
    scheduledRecoveries.isNotEmpty() || checkpoint != null || reconciliation != null

// Keep ledger positions and message identities intact for approvals, reply actions and forks.
internal fun ChatState.assistantTurns(turns: Long): ChatState {
    var remaining = turns.coerceAtLeast(1)
    val start = messages.indexOfLast { message ->
        if (message.role == MessageRole.USER && message.taskEventId == null) remaining--
        remaining == 0L
    }.coerceAtLeast(0)
    return copy(messages = messages.drop(start), messageOffset = messageOffset + start,
        older = null, loadingOlder = false)
}

@Composable
internal fun QuickEntrySurface(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    controls: QuickEntryControls,
    autoStartVoiceToken: Int = 0,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val paper = if (colors.surface.luminance() < 0.5f) colors.surfaceContainerHigh else colors.surfaceContainerLowest
    val state = snapshot.chat
    val draft = snapshot.draft
    val dictation = remember { mutableStateOf<Dictation?>(null) }
    val listening = dictation.value?.listening == true
    var choosing by rememberSaveable(state.sessionId) { mutableStateOf(false) }
    if (choosing) ChatModelSheet(snapshot, actions) { choosing = false }
    val available = chatComposerAvailability(state, snapshot.models.saving || snapshot.persona.busy, draft)
    val canCapture = available.edit && state.sessionId != null && !controls.capturing && !controls.receiving &&
        !listening && draft.images.size < MAX_USER_IMAGES_PER_MESSAGE
    val attached = draft.images.isNotEmpty() || draft.documents.isNotEmpty()
    val working = state.hasAssistantWork() || snapshot.stream.isNotEmpty() || snapshot.liveReasoning.isNotEmpty()
    // A new request has a dedicated chat. Recreation can rejoin a running turn.
    val initialCount = rememberSaveable(state.sessionId) { state.acceptedMessages }
    var joinedExistingTurn by rememberSaveable(state.sessionId) { mutableStateOf(false) }
    LaunchedEffect(state.active, state.pending, state.acceptedMessages) {
        if ((state.active || state.pending) && state.acceptedMessages == initialCount) joinedExistingTurn = true
    }
    val turns = state.acceptedMessages - initialCount + if (joinedExistingTurn) 1L else 0L
    val showTurn = working || turns > 0 || (controls.assistantId != null && state.messages.isNotEmpty())
    val reply = showTurn || draft.error != null
    val feedback = controls.feedbackFor(state, initialCount)
    val suggest = !reply && !listening && draft.text.isEmpty() && !attached && feedback == null &&
        !controls.receiving && !controls.capturing
    val hint = strings.get(when {
        listening -> R.string.voice_listening
        attached -> R.string.quick_dock_attached
        reply -> R.string.quick_dock_follow_up
        else -> R.string.quick_dock_hint
    })
    val entrance = remember { Animatable(0f) }
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var focusPending by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) { entrance.animateTo(1f, tween(270)) }
    val entered by remember { derivedStateOf { entrance.value == 1f } }
    val capture = {
        manager.clearFocus()
        keyboard?.hide()
        controls.capture()
    }
    val dismiss = strings.get(R.string.quick_dock_dismiss)
    CompositionLocalProvider(LocalAssistantDictation provides dictation) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            LaunchedEffect(entered, state.loading, state.sessionId, controls.requestKeyboard, listening, available.edit) {
                if (listening) {
                    manager.clearFocus()
                    keyboard?.hide()
                    focusPending = false
                }
                if (entered && focusPending && !state.loading && state.sessionId != null && controls.requestKeyboard) {
                    if (autoStartVoiceToken != 0 || reply || controls.receiving || controls.capturing || choosing || controls.retry != null) {
                        focusPending = false
                    } else if (available.edit) {
                        focusPending = false
                        focus.requestFocus()
                    }
                }
            }
            val cardLimit = maxHeight * 0.56f
            AssistantBackdrop(entrance, reply, dictation.value, Modifier.matchParentSize()
                .clickable(enabled = !controls.capturing, interactionSource = remember { MutableInteractionSource() },
                    indication = null, onClick = controls.close)
                .semantics { contentDescription = dismiss })
            Column(Modifier.safeDrawingPadding().widthIn(max = 640.dp).fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .graphicsLayer {
                    alpha = entrance.value
                    translationY = (1f - entrance.value) * 16.dp.toPx()
                }, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)) {
                if (reply) {
                    val page = remember(state, turns, showTurn) {
                        if (showTurn && controls.assistantId != null) state
                        else if (showTurn) state.assistantTurns(turns)
                        else state.copy(messages = emptyList(), older = null, loadingOlder = false)
                    }
                    var drag by remember { mutableFloatStateOf(0f) }
                    val offset by animateFloatAsState(drag, tween(90))
                    Surface(modifier = Modifier.weight(1f, fill = false).heightIn(max = cardLimit).fillMaxWidth()
                        .graphicsLayer { translationY = offset; alpha = 1f - (offset / 160.dp.toPx()).coerceIn(0f, 0.7f) },
                        shape = thetaShape(Corner.DOCK), color = paper, shadowElevation = 5.dp) {
                        Column {
                            // Only drag the header, leaving scrolling and selection inside the transcript alone.
                            Column(Modifier.pointerInput(controls.close) {
                                detectVerticalDragGestures(onDragCancel = { drag = 0f }, onDragEnd = {
                                    if (drag > 64.dp.toPx()) controls.close()
                                    drag = 0f
                                }) { _, dy -> drag = (drag + dy).coerceAtLeast(0f) }
                            }.padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Spacer(Modifier.padding(top = 7.dp).size(32.dp, 4.dp).background(colors.outlineVariant, CircleShape))
                                AssistantOptions(snapshot, actions, controls, { choosing = true })
                            }
                            ChatReadingFlow(snapshot.copy(chat = page), actions, compact = true, assistant = true,
                                chromePadding = PaddingValues(horizontal = 14.dp),
                                entryFeedback = if (feedback != null) {
                                    { AssistantFeedback(feedback) }
                                } else null)
                        }
                    }
                } else {
                    if (feedback != null) {
                        Surface(modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                            shape = thetaShape(Corner.TILE), color = paper) {
                            Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) { AssistantFeedback(feedback) }
                        }
                    }
                    if (suggest) {
                        var more by remember { mutableStateOf(false) }
                        if (more) AssistantOptions(snapshot, actions, controls, { choosing = true })
                        AssistantSuggestions(canCapture, { more = !more }) { prompt ->
                            if (canCapture && draft.text.isEmpty() && !attached) {
                                actions.edit(prompt)
                                capture()
                            }
                        }
                    } else if (!listening) AssistantOptions(snapshot, actions, controls, { choosing = true })
                }
                // One mounted editor keeps focus, selection and dictation across reply transitions.
                Surface(modifier = Modifier.fillMaxWidth(), shape = thetaShape(Corner.DOCK),
                    color = paper, shadowElevation = 6.dp,
                    border = BorderStroke(1.dp, geminiAccentBrush(listening, alpha = if (listening) 1f else 0.22f))) {
                    ChatComposerContent(compact = true, snapshot = snapshot, actions = actions,
                        autoStartVoiceToken = autoStartVoiceToken, openModel = { choosing = true },
                        quickHint = hint, quickFocus = focus, quickScreenAction = {
                            val captureLabel = strings.get(if (controls.capturing) R.string.quick_capturing else R.string.quick_capture)
                            ThetaIconButton(onClick = capture, enabled = canCapture,
                                modifier = Modifier.size(48.dp).semantics { contentDescription = captureLabel },
                                contentColor = colors.onSurfaceVariant) {
                                if (controls.capturing) ThetaCircularProgress(size = 18.dp)
                                else Icon(painterResource(R.drawable.ic_quick_capture), null, Modifier.size(20.dp))
                            }
                        })
                }
            }
        }
    }
}

@Composable
private fun AssistantSuggestions(enabled: Boolean, more: () -> Unit, onSuggest: (String) -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val paper = if (colors.surface.luminance() < 0.5f) colors.surfaceContainerHigh else colors.surfaceContainerLowest
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((title, promptId) in listOf(R.string.quick_dock_summary to R.string.quick_workflow_summary_prompt,
                R.string.quick_dock_explain to R.string.quick_dock_explain_prompt,
                R.string.quick_dock_extract to R.string.quick_dock_extract_prompt)) {
                val prompt = strings.get(promptId)
                Box(Modifier.heightIn(min = 48.dp).clip(CircleShape)
                    .clickable(enabled = enabled, role = Role.Button) { onSuggest(prompt) }, contentAlignment = Alignment.Center) {
                    Text(strings.get(title), Modifier.background(paper, CircleShape).padding(horizontal = 11.dp, vertical = 9.dp),
                        style = MaterialTheme.typography.labelLarge, color = colors.onSurface, maxLines = 1)
                }
            }
        }
        ThetaIconButton(onClick = more, modifier = Modifier.size(48.dp), contentColor = colors.onSurfaceVariant) {
            Box(Modifier.size(38.dp).background(paper, CircleShape), contentAlignment = Alignment.Center) {
                Icon(thetaIconPainter(R.drawable.ic_session_more), strings.get(R.string.session_more), Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun AssistantOptions(
    snapshot: ChatUiSnapshot, actions: ChatUiActions, controls: QuickEntryControls, choose: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val paper = if (colors.surface.luminance() < 0.5f) colors.surfaceContainerHigh else colors.surfaceContainerLowest
    val modelTitle = strings.get(R.string.quick_model_title)
    val modelEnabled = !snapshot.models.saving && !snapshot.models.loading && !snapshot.persona.busy
    var top by remember { mutableIntStateOf(0) }
    Row(Modifier.fillMaxWidth().onGloballyPositioned { top = it.positionInWindow().y.roundToInt() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.clip(CircleShape).clickable(enabled = modelEnabled, role = Role.Button, onClick = choose)
                .semantics { contentDescription = modelTitle }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.background(paper, CircleShape).padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    ThetaMascot(Modifier.size(22.dp), active = snapshot.chat.active)
                    Text(snapshot.models.catalog.availableChatModel()?.label ?: strings.get(R.string.quick_model_choose),
                        Modifier.widthIn(max = 160.dp), style = MaterialTheme.typography.labelLarge, color = colors.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(thetaIconPainter(R.drawable.ic_chat_chevron_down), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                }
            }
            ComposerReasoningControl(snapshot, actions, top)
        }
        Row(Modifier.background(paper, CircleShape)) {
            ThetaIconButton(onClick = controls.expand, modifier = Modifier.size(48.dp), contentColor = colors.onSurfaceVariant,
                enabled = !controls.capturing && !controls.receiving && !snapshot.draft.importing) {
                Icon(painterResource(R.drawable.ic_quick_expand), strings.get(R.string.quick_expand), Modifier.size(19.dp))
            }
            ThetaIconButton(onClick = controls.close, enabled = !controls.capturing,
                modifier = Modifier.size(48.dp), contentColor = colors.onSurfaceVariant) {
                Icon(thetaIconPainter(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_close), Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun AssistantFeedback(controls: QuickEntryControls) {
    val strings = uiStrings()
    controls.message?.let { Text(strings.get(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    controls.retry?.let { retry ->
        ThetaActionGroup {
            ThetaTextButton(onClick = retry) { Text(strings.get(R.string.quick_share_retry)) }
            ThetaTextButton(onClick = controls.close) { Text(strings.get(R.string.quick_share_dismiss)) }
        }
    }
}

/** No composer is safe here until the original share target is ready. */
@Composable
internal fun ShareUnavailable(message: Int, retry: (() -> Unit)?, dismiss: () -> Unit) {
    val strings = uiStrings()
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 3.dp) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(20.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(strings.get(message))
                ThetaActionGroup {
                    if (retry != null) ThetaTextButton(onClick = retry) { Text(strings.get(R.string.quick_share_retry)) }
                    ThetaTextButton(onClick = dismiss) { Text(strings.get(R.string.quick_share_dismiss)) }
                }
            }
        }
    }
}
