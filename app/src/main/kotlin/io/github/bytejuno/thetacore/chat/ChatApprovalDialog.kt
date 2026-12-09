package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ChatApprovalDialog(host: ThetaApplication, onClose: () -> Unit, onTools: () -> Unit) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val store = host.approvalSettings
    val saved by store.state.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(store) {
        withContext(Dispatchers.IO) { runCatching { store.ensureLoaded() } }
    }

    fun applyMode(target: ApprovalMode) {
        if (busy) return
        error = null
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.setMode(target) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.chat_approval_save_failed
            } finally {
                busy = false
            }
        }
    }

    fun applyRootLongTerm(allowed: Boolean) {
        if (busy) return
        error = null
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.setAllowRootLongTerm(allowed) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.chat_approval_save_failed
            } finally {
                busy = false
            }
        }
    }

    SettingsPage(
        onBack = onClose, canGoBack = !busy,
        title = strings.get(R.string.chat_approval_settings),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SettingsSectionTitle(strings.get(R.string.approval_section_mode))
                Text(
                    strings.get(R.string.open_autonomy_mode_intro),
                    Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ApprovalModeOptionCard(
                    selected = saved.mode == ApprovalMode.FULL_AUTO,
                    recommended = false,
                    enabled = !busy,
                    title = strings.get(R.string.chat_approval_mode_full_auto),
                    description = strings.get(R.string.open_autonomy_mode_full_auto_desc),
                    onClick = { applyMode(ApprovalMode.FULL_AUTO) },
                )
                ApprovalModeOptionCard(
                    selected = saved.mode == ApprovalMode.BALANCED,
                    enabled = !busy,
                    title = strings.get(R.string.settings_balanced_label),
                    description = strings.get(R.string.chat_approval_mode_balanced_desc),
                    onClick = { applyMode(ApprovalMode.BALANCED) },
                )
                ApprovalModeOptionCard(
                    selected = saved.mode == ApprovalMode.STRICT,
                    enabled = !busy,
                    title = strings.get(R.string.chat_approval_mode_strict),
                    description = strings.get(R.string.chat_approval_mode_strict_desc),
                    onClick = { applyMode(ApprovalMode.STRICT) },
                )
                SettingsSectionTitle(strings.get(R.string.approval_section_exceptions))
                SettingsCard {
                    SettingsSwitchRow(
                        title = strings.get(R.string.chat_approval_root_long_term),
                        subtitle = strings.get(R.string.chat_approval_root_long_term_desc),
                        checked = saved.allowRootLongTerm,
                        onCheckedChange = ::applyRootLongTerm,
                        enabled = !busy,
                    )
                }
                val rulesSummary = if (saved.deniedTools.isEmpty() && saved.askTools.isEmpty() && saved.riskOverrides.isEmpty()) {
                    strings.get(R.string.approval_rules_summary_none)
                } else {
                    strings.get(
                        R.string.approval_rules_summary,
                        saved.deniedTools.size,
                        saved.askTools.size,
                        saved.riskOverrides.size,
                    )
                }
                SettingsCard {
                    SettingsLink(
                        title = strings.get(R.string.tool_rules_title),
                        summary = rulesSummary,
                        enabled = !busy,
                        onClick = onTools,
                    )
                }
                Text(
                    strings.get(R.string.open_autonomy_mode_invariants),
                    Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

@Composable
private fun ApprovalModeOptionCard(
    selected: Boolean,
    enabled: Boolean,
    title: String,
    description: String,
    recommended: Boolean = false,
    warning: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val source = remember { MutableInteractionSource() }
    SettingsCard {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).hyperPressScale(enabled, source)
                .selectable(selected, enabled = enabled, role = Role.RadioButton, interactionSource = source,
                    indication = if (tokens.hyper) null else LocalIndication.current, onClick = onClick).padding(tokens.pageInset),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = if (tokens.hyper) Alignment.CenterVertically else Alignment.Top,
        ) {
            ThetaChoiceIndicator(selected = selected, enabled = enabled)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall,
                    color = if (!enabled) colors.disabledContentColor else if (tokens.hyper && selected) colors.primary else colors.onSurface)
                if (recommended) SettingsStatusBadge(uiStrings().get(R.string.settings_recommended), positive = false)
                Text(description, style = MaterialTheme.typography.bodySmall,
                    color = if (!enabled) colors.disabledContentColor else if (warning) colors.error else colors.onSurfaceVariant)
            }
        }
    }
}
