package io.github.bytejuno.thetacore.chat

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsPage
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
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
                SettingsCard {
                    SettingsSwitchRow(
                        title = strings.get(R.string.chat_approval_root_long_term),
                        subtitle = strings.get(R.string.chat_approval_root_long_term_desc),
                        checked = saved.allowRootLongTerm,
                        onCheckedChange = ::applyRootLongTerm,
                        enabled = !busy,
                    )
                    SettingsCardDivider(insetStart = 0.dp)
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
                    SettingsLink(
                        title = strings.get(R.string.tool_rules_title),
                        summary = rulesSummary,
                        enabled = !busy,
                        onClick = onTools,
                    )
                }
                error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
