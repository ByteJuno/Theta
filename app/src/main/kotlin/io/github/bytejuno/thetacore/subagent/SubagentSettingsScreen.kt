package io.github.bytejuno.thetacore.subagent

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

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
                    if (hyper) {
                        val isDark = colors.surface.luminance() < 0.5f
                        val bg = if (active) colors.primaryContainer else Color.Transparent
                        val rim = when {
                            active && enabled -> colors.primary
                            active -> colors.primary.copy(alpha = 0.45f)
                            enabled -> colors.outlineVariant.copy(alpha = if (isDark) 0.42f else 0.52f)
                            else -> colors.outlineVariant.copy(alpha = 0.22f)
                        }
                        val fg = when {
                            !enabled -> colors.disabledContentColor
                            active -> colors.onPrimaryContainer
                            else -> colors.onSurface
                        }
                        val tileCorner = thetaCorner(Corner.TILE)
                        WithSafeSquircle {
                            Box(
                                Modifier.weight(1f).heightIn(min = 44.dp)
                                    .squircleSurface(color = bg, cornerRadius = tileCorner)
                                    .squircleBorder(if (active) 1.5.dp else 1.dp, rim, cornerRadius = tileCorner)
                                    .selectable(active, enabled = enabled, role = Role.RadioButton) { select(value) }
                                    .semantics { contentDescription = spoken },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    value.toString(),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    color = fg,
                                )
                            }
                        }
                    } else {
                        Surface(modifier = Modifier.weight(1f),
                            color = if (active) colors.primary else colors.surfaceContainerHigh,
                            contentColor = if (active) colors.onPrimary else colors.onSurface,
                            shape = MaterialTheme.shapes.medium) {
                            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(active, enabled = enabled, role = Role.RadioButton) { select(value) }
                                .semantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
                                Text(value.toString(), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
                repeat(4 - values.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
