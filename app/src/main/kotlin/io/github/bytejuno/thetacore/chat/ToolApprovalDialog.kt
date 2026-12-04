package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.ledger.Risk
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ToolApprovalDialog(host: ThetaApplication, onClose: () -> Unit) {
    val strings = uiStrings()
    val store = host.approvalSettings
    val saved by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<ToolApprovalSnapshot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }

    fun update(change: ((HostToolExecutionService) -> Unit)? = null) {
        if (busy) return
        busy = true
        error = false
        completed = false
        scope.launch {
            try {
                snapshot = withContext(Dispatchers.IO) {
                    store.ensureLoaded()
                    val service = host.hostTools()
                    service.catalog.gate.withGate {
                        change?.invoke(service)
                        toolApprovalSnapshot(service, store.current())
                    }
                }
                completed = change != null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(store) { update() }
    SettingsPage(
        onBack = onClose, canGoBack = !busy,
        title = strings.get(R.string.tool_rules_title),
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(strings.get(R.string.tool_rules_explanation), style = MaterialTheme.typography.bodySmall)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error || saved.rulesUnavailable) Text(strings.get(R.string.tool_rules_failed), color = MaterialTheme.colorScheme.error)
                if (completed) Text(strings.get(R.string.tool_rules_saved))
                TextButton(onClick = { update() }, enabled = !busy) { Text(strings.get(R.string.tool_rules_refresh)) }
                snapshot?.let { data ->
                    ToolRulesContent(data, saved, busy, revoke = { key ->
                        update { service ->
                            val grants = service.ledger.permanentGrants().filter {
                                key == null || (it.definition.toolKey == key.first && it.definition.digest == key.second)
                            }
                            store.revoke(grants.map { it.receiptId }.toSet())
                        }
                    }, deny = { key, denied ->
                        update { store.setToolRule(key, denied, store.current().riskOverrides[key]) }
                    }, setRisk = { key, risk ->
                        update { store.setToolRule(key, key in store.current().deniedTools, risk) }
                    }, ask = { key, askBeforeRun ->
                        update { store.setToolAsk(key, askBeforeRun) }
                    })
                }
            }
        },
    )
}

@Composable
internal fun ToolRulesContent(data: ToolApprovalSnapshot, saved: ChatApprovalSettings, busy: Boolean,
    revoke: (Pair<String, String>?) -> Unit, deny: (String, Boolean) -> Unit, setRisk: (String, Risk?) -> Unit,
    ask: (String, Boolean) -> Unit = { _, _ -> }) {
    val strings = uiStrings()
    var expandedTool by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmRevokeAll by remember(data.grants) { mutableStateOf(false) }
    Text(strings.get(R.string.tool_rules_grants), style = MaterialTheme.typography.titleMedium)
    if (data.grants.isEmpty()) Text(strings.get(R.string.tool_rules_no_grants))
    for ((key, grants) in data.grants.groupBy { it.definition.toolKey to it.definition.digest }) {
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(grants.first().definition.name, style = MaterialTheme.typography.titleSmall)
                Text(key.first, style = MaterialTheme.typography.bodySmall)
                Text(strings.get(R.string.tool_rules_grant_detail,
                    strings.get(riskLabel(grants.maxOf { it.risk })), key.second.take(12)))
                TextButton(enabled = !busy && !saved.rulesUnavailable, onClick = {
                    revoke(key)
                }) { Text(strings.get(R.string.tool_rules_revoke)) }
            }
        }
    }
    if (data.hasRevocableGrants) TextButton(enabled = !busy && !saved.rulesUnavailable, onClick = { confirmRevokeAll = true }) {
        Text(strings.get(R.string.tool_rules_revoke_all))
    }
    if (confirmRevokeAll && data.hasRevocableGrants && !saved.rulesUnavailable) {
        Text(strings.get(R.string.tool_rules_revoke_confirm))
        TextButton(enabled = !busy, onClick = {
            confirmRevokeAll = false
            revoke(null)
        }) { Text(strings.get(R.string.tool_rules_revoke_all)) }
        TextButton(enabled = !busy, onClick = { confirmRevokeAll = false }) { Text(strings.get(R.string.cancel)) }
    }
    Text(strings.get(R.string.tool_rules_tools), style = MaterialTheme.typography.titleMedium)
    if (data.tools.isEmpty()) Text(strings.get(R.string.tool_rules_no_tools))
    data.tools.forEach { tool ->
        SettingsCard {
            val denied = tool.toolKey in saved.deniedTools
            val askBeforeRun = tool.toolKey in saved.askTools
            val risk = saved.riskOverrides[tool.toolKey]
            Row(Modifier.fillMaxWidth().clickable { expandedTool = if (expandedTool == tool.toolKey) null else tool.toolKey }
                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(tool.name, style = MaterialTheme.typography.titleSmall)
                    Text(strings.get(when {
                        denied -> R.string.tool_rules_deny
                        askBeforeRun -> R.string.open_autonomy_tool_ask_summary
                        else -> risk?.let(::riskLabel) ?: R.string.tool_rules_default
                    }), style = MaterialTheme.typography.bodySmall)
                }
                SettingsStatusBadge(strings.get(riskLabel(tool.declaredRisk)), positive = false)
                ThetaExpandChevron(expandedTool == tool.toolKey)
            }
            ThetaExpandable(expandedTool == tool.toolKey) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tool.toolKey, style = MaterialTheme.typography.bodySmall)
                Text(strings.get(R.string.tool_rules_declared, strings.get(riskLabel(tool.declaredRisk))))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(strings.get(R.string.tool_rules_deny), Modifier.weight(1f))
                    ThetaSwitch(checked = tool.toolKey in saved.deniedTools, enabled = !busy && !saved.rulesUnavailable,
                        onCheckedChange = { deny(tool.toolKey, it) })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(strings.get(R.string.open_autonomy_tool_ask), Modifier.weight(1f))
                    ThetaSwitch(checked = askBeforeRun, enabled = !busy && !saved.rulesUnavailable,
                        onCheckedChange = { ask(tool.toolKey, it) })
                }
                Text(strings.get(R.string.tool_rules_minimum_risk), style = MaterialTheme.typography.labelLarge)
                val choices = listOf<Risk?>(null) + Risk.entries.filter { it >= tool.declaredRisk }
                choices.forEach { risk ->
                    val selected = saved.riskOverrides[tool.toolKey] == risk
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !busy && !saved.rulesUnavailable,
                        onClick = { setRisk(tool.toolKey, risk) }) {
                        ThetaChoiceIndicator(selected = selected, enabled = !busy && !saved.rulesUnavailable)
                        Spacer(Modifier.width(8.dp))
                        Text(strings.get(risk?.let(::riskLabel) ?: R.string.tool_rules_default), Modifier.weight(1f))
                    }
                }
            } }
        }
    }
}

private fun riskLabel(risk: Risk): Int = when (risk) {
    Risk.READ -> R.string.tool_rules_risk_read
    Risk.WRITE -> R.string.tool_rules_risk_write
    Risk.DEVICE_CONTROL -> R.string.tool_rules_risk_device
    Risk.ROOT -> R.string.tool_rules_risk_root
}
