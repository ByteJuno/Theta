package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import androidx.compose.ui.graphics.luminance
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.agent.ledger.Risk
import io.github.bytejuno.thetacore.agent.ledger.Source
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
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
        headerAction = { TextButton(onClick = { update() }, enabled = !busy) { Text(strings.get(R.string.tool_rules_refresh)) } },
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(strings.get(R.string.tool_rules_explanation), style = MaterialTheme.typography.bodySmall)
                if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
                if (error || saved.rulesUnavailable) Text(strings.get(R.string.tool_rules_failed), color = MaterialTheme.colorScheme.error)
                if (completed) Text(strings.get(R.string.tool_rules_saved))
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

private enum class ToolRuleFilter(val label: Int) {
    ALL(R.string.tool_rules_filter_all),
    GRANTS(R.string.tool_rules_filter_grants),
    CUSTOM(R.string.tool_rules_filter_custom),
}

@Composable
internal fun ToolRulesContent(data: ToolApprovalSnapshot, saved: ChatApprovalSettings, busy: Boolean,
    revoke: (Pair<String, String>?) -> Unit, deny: (String, Boolean) -> Unit, setRisk: (String, Risk?) -> Unit,
    ask: (String, Boolean) -> Unit = { _, _ -> }) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    var expandedTool by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ToolRuleFilter.ALL) }
    var confirmRevokeAll by remember(data.grants) { mutableStateOf(false) }
    val grantedKeys = remember(data.grants) { data.grants.map { it.definition.toolKey }.toSet() }
    val grantMaxRiskByKey = remember(data.grants) {
        data.grants.groupBy { it.definition.toolKey }.mapValues { (_, list) -> list.maxOf { it.risk } }
    }
    ThetaTextField(
        value = search,
        containerColor = if (tokens.hyper && !isDark) colors.surfaceContainerLowest else null,
        onValueChange = { if (it.length <= 128) search = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(strings.get(R.string.tool_rules_search)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp)) },
        trailingIcon = if (search.isNotEmpty()) { { IconButton(onClick = { search = String() }) {
            Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear), Modifier.size(18.dp))
        } } } else null,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ToolRuleFilter.entries.forEach { option ->
            ThetaFilterChip(
                selected = filter == option,
                onClick = { filter = option },
                label = strings.get(option.label),
            )
        }
    }
    if (filter == ToolRuleFilter.ALL || filter == ToolRuleFilter.GRANTS) {
        SettingsSectionTitle(strings.get(R.string.tool_rules_grants))
        val filteredGrants = data.grants.groupBy { it.definition.toolKey to it.definition.digest }.filter { (key, grants) ->
            val q = search.trim()
            if (q.isEmpty()) true
            else {
                val readable = builtinTitleForKey(key.first)?.let { strings.get(it) } ?: grants.first().definition.name
                readable.contains(q, true) || key.first.contains(q, true) || grants.first().definition.name.contains(q, true)
            }
        }
        if (filteredGrants.isEmpty()) Text(strings.get(R.string.tool_rules_no_grants))
        for ((key, grants) in filteredGrants) {
            val readableName = builtinTitleForKey(key.first)?.let { strings.get(it) } ?: grants.first().definition.name
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(readableName, style = MaterialTheme.typography.titleSmall)
                    Text(key.first, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Text(strings.get(R.string.tool_rules_grant_detail,
                        strings.get(riskLabel(grants.maxOf { it.risk })), key.second.take(12)))
                    TextButton(enabled = !busy && !saved.rulesUnavailable, onClick = {
                        revoke(key)
                    }) { Text(strings.get(R.string.tool_rules_revoke), color = colors.error) }
                }
            }
        }
        if (data.hasRevocableGrants) TextButton(enabled = !busy && !saved.rulesUnavailable, onClick = { confirmRevokeAll = true }) {
            Text(strings.get(R.string.tool_rules_revoke_all), color = colors.error)
        }
        if (confirmRevokeAll && data.hasRevocableGrants && !saved.rulesUnavailable) {
            ThetaConfirmDialog(
                title = strings.get(R.string.tool_rules_revoke_all),
                message = strings.get(R.string.tool_rules_revoke_confirm),
                confirmLabel = strings.get(R.string.tool_rules_revoke_all),
                dismissLabel = strings.get(R.string.cancel),
                confirmEnabled = !busy,
                dismissEnabled = !busy,
                destructive = true,
                onConfirm = { confirmRevokeAll = false; revoke(null) },
                onDismiss = { if (!busy) confirmRevokeAll = false },
            )
        }
    }
    SettingsSectionTitle(strings.get(R.string.tool_rules_tools))
    val q = search.trim()
    val filteredTools = data.tools.filter { tool ->
        val readable = builtinTitleForKey(tool.toolKey)?.let { strings.get(it) } ?: tool.name
        val matchesSearch = q.isEmpty() || readable.contains(q, true) || tool.name.contains(q, true) || tool.toolKey.contains(q, true)
        val hasCustom = tool.toolKey in saved.deniedTools || tool.toolKey in saved.askTools || saved.riskOverrides.containsKey(tool.toolKey)
        val matchesFilter = when (filter) {
            ToolRuleFilter.ALL -> true
            ToolRuleFilter.GRANTS -> tool.toolKey in grantedKeys
            ToolRuleFilter.CUSTOM -> hasCustom
        }
        matchesSearch && matchesFilter
    }
    if (data.tools.isEmpty()) Text(strings.get(R.string.tool_rules_no_tools))
    else if (filteredTools.isEmpty()) Text(strings.get(R.string.tool_rules_no_matches), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    filteredTools.forEach { tool ->
        SettingsCard {
            val denied = tool.toolKey in saved.deniedTools
            val askBeforeRun = tool.toolKey in saved.askTools
            val riskOverride = saved.riskOverrides[tool.toolKey]
            val effectiveRisk = maxOf(tool.declaredRisk, riskOverride ?: Risk.READ)
            val grantRisk = grantMaxRiskByKey[tool.toolKey]
            val permitsLongTerm = effectiveRisk != Risk.ROOT || saved.allowRootLongTerm
            val hasEffectiveGrant = grantRisk != null && grantRisk >= effectiveRisk && permitsLongTerm
            val readableName = builtinTitleForKey(tool.toolKey)?.let { strings.get(it) } ?: tool.name
            val modeName = when (saved.mode) {
                ApprovalMode.FULL_AUTO -> strings.get(R.string.chat_approval_mode_full_auto)
                ApprovalMode.BALANCED -> strings.get(R.string.settings_balanced_label)
                ApprovalMode.STRICT -> strings.get(R.string.chat_approval_mode_strict)
            }
            val effectiveOutcome = when {
                denied -> strings.get(R.string.tool_rules_effective_deny)
                askBeforeRun -> strings.get(R.string.tool_rules_effective_ask_rule)
                saved.mode == ApprovalMode.FULL_AUTO -> strings.get(R.string.tool_rules_effective_auto_full)
                hasEffectiveGrant -> strings.get(R.string.tool_rules_effective_auto_grant)
                saved.mode == ApprovalMode.BALANCED && effectiveRisk in setOf(Risk.READ, Risk.WRITE) ->
                    strings.get(R.string.tool_rules_effective_auto_mode, modeName)
                saved.mode == ApprovalMode.STRICT && effectiveRisk == Risk.READ && tool.source == Source.FIRST_PARTY ->
                    strings.get(R.string.tool_rules_effective_auto_mode, modeName)
                else -> strings.get(R.string.tool_rules_effective_ask_mode, modeName)
            }
            val toolSource = remember { MutableInteractionSource() }
            Row(Modifier.fillMaxWidth().hyperPressScale(true, toolSource)
                .clickable(interactionSource = toolSource, indication = if (tokens.hyper) null else LocalIndication.current) { expandedTool = if (expandedTool == tool.toolKey) null else tool.toolKey }
                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(readableName, style = MaterialTheme.typography.titleSmall)
                    Text(tool.toolKey, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    Text(effectiveOutcome, style = MaterialTheme.typography.bodySmall,
                        color = if (denied) colors.error else colors.primary)
                }
                SettingsStatusBadge(strings.get(riskLabel(effectiveRisk)), positive = false)
                ThetaExpandChevron(expandedTool == tool.toolKey)
            }
            if (expandedTool == tool.toolKey) {
                SettingsCardDivider(insetStart = 0.dp)
                Text(strings.get(R.string.tool_rules_declared, strings.get(riskLabel(tool.declaredRisk))),
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = colors.onSurfaceVariant)
                SettingsSwitchRow(strings.get(R.string.tool_rules_deny), checked = tool.toolKey in saved.deniedTools,
                    enabled = !busy && !saved.rulesUnavailable, onCheckedChange = { deny(tool.toolKey, it) })
                SettingsCardDivider(insetStart = 0.dp)
                SettingsSwitchRow(strings.get(R.string.open_autonomy_tool_ask), checked = askBeforeRun,
                    enabled = !busy && !saved.rulesUnavailable, onCheckedChange = { ask(tool.toolKey, it) })
                SettingsCardDivider(insetStart = 0.dp)
                Text(strings.get(R.string.tool_rules_minimum_risk), Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.labelLarge)
                val choices = listOf<Risk?>(null) + Risk.entries.filter { it >= tool.declaredRisk }
                choices.forEachIndexed { index, risk ->
                    if (index > 0) SettingsCardDivider(insetStart = 0.dp)
                    SettingsRadioRow(
                        label = strings.get(risk?.let(::riskLabel) ?: R.string.tool_rules_default),
                        selected = saved.riskOverrides[tool.toolKey] == risk,
                        enabled = !busy && !saved.rulesUnavailable,
                        onClick = { setRisk(tool.toolKey, risk) },
                    )
                }
            }
        }
    }
}

private fun riskLabel(risk: Risk): Int = when (risk) {
    Risk.READ -> R.string.tool_rules_risk_read
    Risk.WRITE -> R.string.tool_rules_risk_write
    Risk.DEVICE_CONTROL -> R.string.tool_rules_risk_device
    Risk.ROOT -> R.string.tool_rules_risk_root
}
