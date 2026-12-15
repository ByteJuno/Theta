package io.github.bytejuno.thetacore.subagent

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun SubagentSettingsScreen(host: ThetaApplication, back: () -> Unit, manage: () -> Unit) {
    val revision by host.providerSettings.revision.collectAsState()
    val providers by host.plugins.modelProviders.providers.collectAsState()
    val selected by host.plugins.modelProviders.selectedPluginModel.collectAsState()
    var retry by remember { mutableIntStateOf(0) }
    var models by remember { mutableStateOf<ProviderCatalog?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(revision, providers, selected, retry) {
        failed = false
        models = null
        try { models = withContext(Dispatchers.IO) { host.subagentCatalog() } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    SubagentSettings(host.builtinSubagents, models, back, manage, failed) { retry++ }
}

@Composable
internal fun SubagentSettings(runtime: BuiltinSubagents, models: ProviderCatalog?, back: () -> Unit,
    manage: () -> Unit, failed: Boolean = false, retry: () -> Unit = {}) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val config by runtime.preferences.collectAsState()
    val activity by runtime.activity.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }
    val enabled = config.enabled && !busy
    fun change(next: SubagentPreferences) {
        if (busy || next == config) return
        busy = true
        error = false
        scope.launch {
            try { runtime.save(next) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    val choices = remember(models) { models?.choices(ModelPurpose.CHAT, String()).orEmpty() }
    val pinned = config.model
    val current = choices.firstOrNull { it.ref == (pinned ?: models?.bindings?.activeChatModelRef) }
    val levels = remember(models, pinned) { models?.subagentLevels(pinned).orEmpty() }
    val modelSummary = when {
        current == null && pinned != null -> strings.get(R.string.subagents_missing, pinned.modelId)
        current == null -> strings.get(R.string.subagents_empty)
        pinned == null -> strings.get(R.string.subagents_following, current.label)
        else -> strings.get(R.string.subagents_selected, current.provider, current.label)
    }
    SettingsPage(strings.get(R.string.subagents_title), back, canGoBack = !busy, headerAction = {
        TextButton(onClick = { change(SubagentPreferences()) }, enabled = !busy && config != SubagentPreferences()) {
            Text(strings.get(R.string.subagents_reset))
        }
    }) {
        if (error) Text(strings.get(R.string.subagents_failed), color = MaterialTheme.colorScheme.error)
        SettingsCard {
            SettingsSwitchRow(strings.get(R.string.subagents_enabled), config.enabled, { change(config.copy(enabled = it)) },
                subtitle = strings.get(R.string.subagents_hint), enabled = !busy)
        }
        if (config.enabled || activity.running + activity.waiting > 0) {
            SettingsHintText(strings.get(R.string.subagents_activity, activity.running, activity.waiting))
        }
        if (config.enabled) {
            SettingsSectionTitle(strings.get(R.string.subagents_models))
            when {
                failed -> SettingsEmptyStateCard(R.drawable.ic_settings_models, strings.get(R.string.subagents_load_failed),
                    strings.get(R.string.subagents_follow), strings.get(R.string.subagents_retry), onAction = retry)
                models == null -> ThetaLinearProgress(Modifier.fillMaxWidth())
                else -> SettingsCard {
                    SettingsLink(strings.get(R.string.subagents_model), modelSummary, enabled = enabled) { picker = true }
                    if (choices.isEmpty() || current == null) {
                        SettingsCardDivider()
                        SettingsLink(strings.get(R.string.chat_profile_manage), null, enabled = enabled, onClick = manage)
                    }
                    if (levels.isNotEmpty()) {
                        SettingsCardDivider()
                        Options(strings.get(R.string.subagents_reasoning), listOf(null) + levels,
                            config.reasoning?.takeIf { it in levels }, enabled, { level ->
                                reasoningResource(level)?.let { strings.get(it) } ?: level.orEmpty()
                            }) {
                            change(config.copy(reasoning = it))
                        }
                    }
                }
            }
            SettingsSectionTitle(strings.get(R.string.subagents_limits))
            SettingsCard {
                LimitGrid(strings.get(R.string.subagents_parallel), (1..8).toList(), config.parallel, enabled) {
                    change(config.copy(parallel = it))
                }
                SettingsCardDivider()
                LimitGrid(strings.get(R.string.subagents_steps), (listOf(1, 4, 8, 16, 24, 32, 48, 64) + config.steps).distinct().sorted(),
                    config.steps, enabled) { change(config.copy(steps = it)) }
            }
            SettingsHintText(strings.get(R.string.subagents_note))
        }
    }
    if (picker && models != null && config.enabled) {
        ProviderModelSheet(catalog = models.copy(bindings = models.bindings.copy(activeChatModelRef = pinned)),
            purpose = ModelPurpose.CHAT, enabled = enabled, busy = busy, error = null, close = { picker = false },
            select = { picker = false; change(config.select(it, models)) }, manage = { picker = false; manage() },
            groupByProvider = true, header = {
                Text(strings.get(R.string.subagents_model), style = MaterialTheme.typography.titleLarge)
                SettingsRadioRow(strings.get(R.string.subagents_follow), pinned == null, enabled,
                    subtitle = models.availableChatModel()?.label) {
                    picker = false
                    change(config.select(null, models))
                }
            })
    }
}

@Composable
private fun LimitGrid(title: String, choices: List<Int>, selected: Int, enabled: Boolean, select: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val hyper = LocalThetaThemeTokens.current.hyper
    val strings = uiStrings()
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))
        choices.chunked(4).forEach { values ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                values.forEach { value ->
                    val active = value == selected
                    val spoken = strings.get(R.string.subagents_limit_label, title, value)
                    Surface(modifier = Modifier.weight(1f),
                        color = if (active) colors.primary else colors.surfaceContainerHigh,
                        contentColor = if (active) colors.onPrimary else colors.onSurface,
                        shape = if (hyper) RoundedCornerShape(14.dp) else MaterialTheme.shapes.medium) {
                        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(active, enabled = enabled, role = Role.RadioButton) { select(value) }
                            .semantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
                            Text(value.toString(), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                repeat(4 - values.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun <T> Options(title: String, choices: List<T>, selected: T, enabled: Boolean,
    label: @Composable (T) -> String, select: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            choices.forEach { choice ->
                ThetaFilterChip(choice == selected, { select(choice) }, label(choice), enabled = enabled)
            }
        }
    }
}
