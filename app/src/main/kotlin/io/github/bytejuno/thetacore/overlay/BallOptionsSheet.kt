package io.github.bytejuno.thetacore.overlay

import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.runningSessionIds
import io.github.bytejuno.thetacore.entry.QuickWorkflowPreset
import io.github.bytejuno.thetacore.entry.QuickWorkflowPresets
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlin.math.roundToInt

private val sizes = listOf(36 to R.string.ball_small, 48 to R.string.ball_regular, 60 to R.string.ball_large)

@Composable
internal fun BallOptionsLink(ball: QuickFloatingBall, store: QuickWorkflowPresets) {
    val strings = uiStrings()
    val current by ball.options.collectAsState()
    var items by remember { mutableStateOf<List<QuickWorkflowPreset>?>(null) }
    val title = when (current.tap) {
        BallOptions.MENU -> strings.get(R.string.ball_menu)
        BallOptions.ASK -> strings.get(R.string.quick_widget_ask)
        BallOptions.CAPTURE -> strings.get(R.string.quick_widget_capture)
        else -> strings.get(R.string.ball_workflow)
    }
    SettingsLink(strings.get(R.string.ball_options), strings.get(R.string.ball_prefs_summary, title,
        strings.get(sizes.first { it.first == current.diameter }.second), current.opacity)) { items = store.read() }
    val hidden by ball.hidden.collectAsState()
    if (hidden) {
        SettingsLink(strings.get(R.string.ball_resume), strings.get(R.string.ball_asleep)) { ball.setEnabled(true) }
    }
    items?.let { list -> EditBallOptions(ball, store, list) { items = null } }
}

@Composable
internal fun BallShortcutPanel(host: ThetaApplication, resumed: Boolean) {
    val ball = host.quickFloatingBall
    val command by ball.panel.collectAsState()
    if (!resumed || command == null) return
    val strings = uiStrings()
    when (command) {
        BallCommand.NEW -> {
            val chat by host.chat.state.collectAsState()
            LaunchedEffect(chat.loading) {
                if (!chat.loading && ball.panel.value == BallCommand.NEW) {
                    ball.dismissPanel()
                    host.chat.newSession()
                }
            }
        }
        BallCommand.SETTINGS -> {
            val store = remember(host) { QuickWorkflowPresets(host) }
            EditBallOptions(ball, store, remember(store) { store.read() }, ball::dismissPanel)
        }
        BallCommand.SWITCH -> {
            val chat by host.chat.state.collectAsState()
            val running = remember(chat.activeSessionIds, chat.sessionId, chat.active,
                chat.monitoringSessionIds, chat.pendingWakeups) { chat.runningSessionIds }
            ThetaBottomSheet(onDismissRequest = ball::dismissPanel, skipPartiallyExpanded = true) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())) {
                    Text(strings.get(R.string.ball_switch), style = MaterialTheme.typography.titleLarge)
                    chat.sessions.forEach { session ->
                        val selected = chat.sessionId == session.sessionId
                        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                            ball.dismissPanel()
                            if (!selected) host.chat.select(session.sessionId)
                        }.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ThetaChoiceIndicator(selected, enabled = true)
                            Text(session.title?.takeIf { it.isNotBlank() } ?: strings.get(R.string.ball_untitled),
                                Modifier.weight(1f), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            if (session.sessionId in running) Text(strings.get(R.string.drawer_running),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (chat.moreSessionsAvailable) ThetaTextButton(onClick = { host.chat.moreSessions() }) {
                        Text(strings.get(R.string.ball_more))
                    }
                }
            }
        }
        else -> Unit
    }
}

@Composable
private fun EditBallOptions(ball: QuickFloatingBall, store: QuickWorkflowPresets,
    initial: List<QuickWorkflowPreset>, close: () -> Unit) {
    val current by ball.options.collectAsState()
    var list by remember { mutableStateOf(initial) }
    DisposableEffect(ball) {
        ball.editingOptions(true)
        onDispose { ball.editingOptions(false) }
    }
    BallOptionsSheet(current.checked(list), list, dismiss = close) { options, reset ->
        val latest = store.read()
        if (options.checked(latest) != options || options.workflow(latest) != options.workflow(list)) {
            list = latest
            false
        } else {
            ball.applyOptions(options, reset)
            close()
            true
        }
    }
}

@Composable
internal fun BallOptionsSheet(initial: BallOptions, items: List<QuickWorkflowPreset>, dismiss: () -> Unit,
    save: (BallOptions, Boolean) -> Boolean) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var draft by remember { mutableStateOf(initial) }
    var reset by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(draft.workflow(items) != null) }
    var missing by remember { mutableStateOf(false) }
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.ball_customize), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(onClick = dismiss) { Text(strings.get(R.string.cancel)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().height(88.dp).background(colors.surfaceContainerHighest, MaterialTheme.shapes.large),
                    contentAlignment = Alignment.Center) {
                    AndroidView(factory = { QuickBallFace(it) },
                        modifier = Modifier.size(draft.targetSize.dp).alpha(draft.alpha).clearAndSetSemantics {},
                        update = { it.bind(draft, resolveOverlayThemePalette(it.context)) })
                }
                Text(strings.get(R.string.ball_diameter), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    sizes.forEach { (dp, title) ->
                        ThetaFilterChip(draft.diameter == dp, { draft = draft.copy(diameter = dp) }, strings.get(title))
                    }
                }
                val opacity = strings.get(R.string.ball_opacity, draft.opacity)
                Text(opacity, style = MaterialTheme.typography.titleMedium)
                ThetaSlider(draft.opacity.toFloat(), { draft = draft.copy(opacity = it.roundToInt()) },
                    Modifier.fillMaxWidth().semantics { contentDescription = opacity }, valueRange = 35f..100f, steps = 12)
                Text(strings.get(R.string.ball_tap), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ThetaFilterChip(!choosing && draft.tap == BallOptions.MENU, {
                        missing = false; choosing = false; draft = draft.copy(tap = BallOptions.MENU)
                    }, strings.get(R.string.ball_menu))
                    ThetaFilterChip(!choosing && draft.tap == BallOptions.ASK, {
                        missing = false; choosing = false; draft = draft.copy(tap = BallOptions.ASK)
                    }, strings.get(R.string.quick_widget_ask))
                    ThetaFilterChip(!choosing && draft.tap == BallOptions.CAPTURE, {
                        missing = false; choosing = false; draft = draft.copy(tap = BallOptions.CAPTURE)
                    }, strings.get(R.string.quick_widget_capture))
                    ThetaFilterChip(choosing, { choosing = true }, strings.get(R.string.ball_workflow), enabled = items.isNotEmpty())
                }
                if (missing) Text(strings.get(R.string.ball_workflow_missing), color = colors.error)
                if (items.isEmpty()) SettingsHintText(strings.get(R.string.ball_empty))
                if (choosing) {
                    Text(strings.get(R.string.ball_workflow_select), style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant)
                    items.forEach { item ->
                        val selected = draft.tap == BallOptions.action(item)
                        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) {
                            draft = draft.copy(tap = BallOptions.action(item)); missing = false
                        }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ThetaChoiceIndicator(selected, enabled = true)
                            Text(item.title, Modifier.weight(1f))
                            if (item.attachScreenshot) Icon(painterResource(R.drawable.ic_chat_camera),
                                strings.get(R.string.quick_workflow_screenshot), tint = colors.onSurfaceVariant)
                        }
                    }
                }
                SettingsHintText(strings.get(R.string.ball_long))
                SettingsHintText(strings.get(R.string.ball_double))
                ThetaDivider()
                val idle = strings.get(R.string.ball_idle, draft.idleOpacity)
                Text(idle, style = MaterialTheme.typography.titleMedium)
                ThetaSlider(draft.idleOpacity.toFloat(), { draft = draft.copy(idleOpacity = it.roundToInt()) },
                    Modifier.fillMaxWidth().semantics { contentDescription = idle }, valueRange = 30f..100f, steps = 13)
                SettingsHintText(strings.get(R.string.ball_idle_hint))
                val animated = strings.get(R.string.ball_animated)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(animated, Modifier.weight(1f))
                    ThetaSwitch(draft.animated, { draft = draft.copy(animated = it) },
                        modifier = Modifier.semantics { contentDescription = animated })
                }
                val tuck = strings.get(R.string.ball_tuck)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tuck, Modifier.weight(1f))
                    ThetaSwitch(draft.tuck, { draft = draft.copy(tuck = it) },
                        modifier = Modifier.semantics { contentDescription = tuck })
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(strings.get(R.string.ball_reset))
                        if (reset) Text(strings.get(R.string.ball_reset_hint), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                    val label = strings.get(R.string.ball_reset)
                    ThetaSwitch(reset, { reset = it }, modifier = Modifier.semantics { contentDescription = label })
                }
            }
            ThetaPrimaryButton(onClick = {
                missing = !save(draft, reset)
                if (missing) draft = draft.copy(tap = BallOptions.MENU)
            },
                enabled = !choosing || draft.workflow(items) != null,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) { Text(strings.get(R.string.ball_save)) }
        }
    }
}
