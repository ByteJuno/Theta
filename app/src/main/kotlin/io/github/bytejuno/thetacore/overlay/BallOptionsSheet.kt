package io.github.bytejuno.thetacore.overlay

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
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
        else -> strings.get(R.string.ball_workflow)
    }
    SettingsLink(strings.get(R.string.ball_options), strings.get(R.string.ball_prefs_summary, title,
        strings.get(sizes.first { it.first == current.diameter }.second), current.opacity)) { items = store.read() }
    items?.let { list ->
        DisposableEffect(ball) {
            ball.editingOptions(true)
            onDispose { ball.editingOptions(false) }
        }
        BallOptionsSheet(current.checked(list), list, dismiss = { items = null }) { options, reset ->
            val latest = store.read()
            if (options.checked(latest) != options || options.workflow(latest) != options.workflow(list)) {
                items = latest
                false
            } else {
                ball.applyOptions(options, reset)
                items = null
                true
            }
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
    val inset = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = inset),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.ball_customize), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = dismiss) { Text(strings.get(R.string.cancel)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().height(88.dp).background(colors.surfaceContainerHighest, MaterialTheme.shapes.large),
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(draft.diameter.dp).alpha(draft.alpha).background(colors.surface, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Image(painterResource(R.drawable.ic_theta_mark), null, Modifier.fillMaxSize(.625f))
                    }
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
                            ThetaCheckbox(selected, null)
                            Text(item.title, Modifier.weight(1f))
                            if (item.attachScreenshot) Icon(painterResource(R.drawable.ic_chat_camera),
                                strings.get(R.string.quick_workflow_screenshot), tint = colors.onSurfaceVariant)
                        }
                    }
                }
                SettingsHintText(strings.get(R.string.ball_long))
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
