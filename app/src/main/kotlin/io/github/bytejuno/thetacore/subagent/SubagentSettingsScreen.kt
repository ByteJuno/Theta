package io.github.bytejuno.thetacore.subagent

import androidx.compose.material3.*
import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun SubagentSettingsScreen(host: ThetaApplication, back: () -> Unit, manage: () -> Unit) {
    WithChatCatalog(host) { models, failed, retry ->
        SubagentSettings(host.builtinSubagents, models, back, manage, failed, retry)
    }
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
    SettingsPage(strings.get(R.string.subagents_title), back, canGoBack = !busy, headerAction = {
        SettingsHeaderTextAction(
            label = strings.get(R.string.subagents_reset),
            enabled = !busy && config != SubagentPreferences(),
        ) { change(SubagentPreferences()) }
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
            TaskModelCard(strings.get(R.string.subagents_model), models, failed, busy, config.model,
                config.reasoning, manage, retry, onModel = { ref, catalog -> change(config.select(ref, catalog)) },
                onReasoning = { change(config.copy(reasoning = it)) })
            SettingsCard {
                SettingsSwitchRow(strings.get(R.string.fork_setting), config.reviewFork,
                    { change(config.copy(reviewFork = it)) },
                    subtitle = strings.get(R.string.fork_setting_hint), enabled = enabled)
            }
            SettingsSectionTitle(strings.get(R.string.subagents_limits))
            SettingsCard {
                SettingsOptions(strings.get(R.string.subagents_parallel), (1..8).toList(), config.parallel, enabled, { it.toString() }) {
                    change(config.copy(parallel = it))
                }
                SettingsCardDivider()
                SettingsOptions(strings.get(R.string.subagents_steps), (listOf(1, 4, 8, 16, 24, 32, 48, 64) + config.steps).distinct().sorted(),
                    config.steps, enabled, { it.toString() }) { change(config.copy(steps = it)) }
                SettingsCardDivider()
                SettingsOptions(strings.get(R.string.subagents_idle_minutes), listOf(1, 2, 5, 10), config.idleMinutes,
                    enabled, { it.toString() }) { change(config.copy(idleMinutes = it)) }
                SettingsCardDivider()
                SettingsOptions(strings.get(R.string.subagents_total_minutes), listOf(10, 20, 30, 60, 120), config.totalMinutes,
                    enabled, { it.toString() }) { change(config.copy(totalMinutes = it)) }
            }
            SettingsHintText(strings.get(R.string.subagents_note))
        }
    }
}
