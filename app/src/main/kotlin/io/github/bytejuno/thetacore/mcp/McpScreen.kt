package io.github.bytejuno.thetacore.mcp

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsItemGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import io.github.bytejuno.thetacore.settings.AddAction
import io.github.bytejuno.thetacore.settings.ItemMenu
import io.github.bytejuno.thetacore.settings.ItemAction
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import io.github.bytejuno.thetacore.settings.SettingsRadioGroup
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsHintText
import androidx.compose.ui.res.painterResource
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecretTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.chat.AssistantPromptLimits
import io.github.bytejuno.thetacore.chat.mcpRoutingOwnerKey
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.McpPreset
import kotlinx.coroutines.*
import java.net.URI

private enum class McpRoute { LIST, HISTORY, EDIT }

@Composable
internal fun McpScreen(host: ThetaApplication, close: () -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val connections by host.mcp.connections.collectAsState()
    val assistantConfig by host.assistantSettings.state.collectAsState()
    val loadFailed by host.mcp.loadFailed.collectAsState()
    val recoveryBlocked by host.mcp.recoveryBlocked.collectAsState()
    val replacementAllowed by host.mcp.replacementAllowed.collectAsState()
    var presets by remember { mutableStateOf<List<McpPreset>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<McpConnectionView?>(null) }
    var preset by remember { mutableStateOf<McpPreset?>(null) }
    var replacing by remember { mutableStateOf(false) }
    var history by rememberSaveable { mutableStateOf(false) }
    fun action(block: suspend () -> Unit) {
        busy = true; error = false
        scope.launch {
            try { block() } catch (c: CancellationException) { throw c }
            catch (_: Exception) { error = true } finally { busy = false }
        }
    }
    LaunchedEffect(Unit) {
        try { host.hostTools(); host.mcp.reload(); presets = host.plugins.activeMcpPresets() }
        catch (c: CancellationException) { throw c }
        catch (_: Exception) { error = true }
        finally { loading = false }
    }
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val canAdd = !busy && !loading && !loadFailed && !recoveryBlocked
    fun startAdd() { selected = null; preset = null; editing = true }
    var lastSelected by remember { mutableStateOf<McpConnectionView?>(null) }
    var lastPreset by remember { mutableStateOf<McpPreset?>(null) }
    var lastReplacing by remember { mutableStateOf(false) }
    SideEffect {
        if (editing) {
            lastSelected = selected
            lastPreset = preset
            lastReplacing = replacing
        }
    }
    val routeKey = when {
        history -> McpRoute.HISTORY
        editing -> McpRoute.EDIT
        else -> McpRoute.LIST
    }
    io.github.bytejuno.thetacore.ui.theme.ThetaSubpageTransition(
        targetState = routeKey,
        depthOf = { if (it == McpRoute.LIST) 0 else 1 },
    ) { activeRoute ->
        when (activeRoute) {
            McpRoute.HISTORY -> McpCallHistory(host.mcp, false) { history = false }
            McpRoute.EDIT -> McpEditor(
                host,
                if (editing) selected else lastSelected,
                if (editing) preset else lastPreset,
                if (editing) replacing else lastReplacing,
            ) { editing = false; replacing = false }
            McpRoute.LIST -> SettingsPage(onBack = close, canGoBack = !busy, title = strings.get(R.string.mcp_title),
        headerAction = { if (connections.isNotEmpty()) AddAction(R.string.mcp_add, canAdd, ::startAdd) },
        content = {
            SettingsCard {
                SettingsLink(strings.get(R.string.mcp_calls_title), strings.get(R.string.mcp_calls_entry),
                    R.drawable.ic_chat_task, !busy) { history = true }
            }
            if (connections.isNotEmpty()) SettingsHintText(strings.get(R.string.mcp_notice))
            val enabledMcpToolCount = connections.filter { it.enabled }.sumOf { it.tools }
            if (enabledMcpToolCount > io.github.bytejuno.thetacore.agent.execution.ToolCatalogLimits.DIRECT_TOOL_LIMIT) {
                SettingsHintText(
                    strings.get(
                        R.string.mcp_catalog_mode_hint,
                        enabledMcpToolCount,
                        io.github.bytejuno.thetacore.agent.execution.ToolCatalogLimits.DIRECT_TOOL_LIMIT,
                    ),
                )
            }
            if (recoveryBlocked) {
                SettingsCard {
                    Text(
                        strings.get(R.string.mcp_recovery_blocked),
                        Modifier.fillMaxWidth().padding(tokens.pageInset),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                    )
                }
            }
            if (loading || busy) ThetaLinearProgress(Modifier.fillMaxWidth())
            if (error || loadFailed) {
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(strings.get(R.string.mcp_error), color = colors.error, style = MaterialTheme.typography.bodySmall)
                        ThetaActionGroup {
                            ThetaTextButton(enabled = !busy, onClick = { action {
                                host.mcp.reload(); presets = host.plugins.activeMcpPresets()
                            } }) { Text(strings.get(R.string.mcp_retry)) }
                            if (replacementAllowed) ThetaTextButton(enabled = !busy, onClick = {
                                selected = null; preset = null; replacing = true; editing = true
                            }) { Text(strings.get(R.string.mcp_replace)) }
                        }
                    }
                }
            }
            if (!loading && !loadFailed && !recoveryBlocked && connections.isEmpty()) {
                SettingsEmptyStateCard(
                    icon = R.drawable.ic_settings_mcp,
                    title = strings.get(R.string.settings_mcp_empty_title),
                    message = strings.get(if (presets.isNotEmpty()) R.string.settings_mcp_empty_hint else R.string.mcp_empty_hint_no_presets),
                    actionLabel = strings.get(R.string.mcp_add),
                    actionEnabled = canAdd,
                    onAction = ::startAdd,
                )
            }
            SettingsItemGroup(connections.size) { index ->
                val c = connections[index]
                key(c.id) {
                    Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(c.name, style = MaterialTheme.typography.titleMedium)
                                Text(URI(c.url).host, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                val routingHint = assistantConfig.routingHint(mcpRoutingOwnerKey(c.id))
                                if (routingHint.isNotBlank()) {
                                    Text(
                                        strings.get(R.string.assistant_routing_hint_preview, routingHint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.primary,
                                    )
                                }
                            }
                            ItemMenu(strings.get(R.string.item_actions, c.name), listOf(
                                ItemAction(R.string.mcp_edit, !busy && !recoveryBlocked) { selected = c; preset = null; editing = true },
                                ItemAction(R.string.mcp_refresh, !busy && !recoveryBlocked && c.enabled && (c.oauthClient == null || c.authorized)) {
                                    action { host.mcp.refresh(c.id) }
                                },
                                ItemAction(R.string.mcp_delete, !busy) {
                                    action {
                                        host.mcp.delete(c.id)
                                        host.assistantSettings.removeRoutingHint(mcpRoutingOwnerKey(c.id))
                                    }
                                },
                            ))
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            SettingsStatusBadge(strings.get(c.stateText(), c.tools), positive = c.enabled)
                            val toggleLabel = strings.get(if (c.enabled) R.string.mcp_disable else R.string.mcp_enable)
                            ThetaSwitch(checked = c.enabled, enabled = !busy && (!recoveryBlocked || c.enabled),
                                modifier = Modifier.semantics { contentDescription = toggleLabel },
                                onCheckedChange = { checked -> action { host.mcp.enable(c.id, checked) } })
                        }
                        if (c.authorized) Text(strings.get(R.string.mcp_oauth_connected), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        ThetaActionGroup {
                            if (c.usesOAuth()) {
                                ThetaTextButton(enabled = !busy && !recoveryBlocked, onClick = { action {
                                    context.openMcpLogin(host.mcp.beginLogin(c.id, c.name, c.url, c.oauthClient.orEmpty()))
                                } }) {
                                    Text(strings.get(if (c.authorized) R.string.mcp_oauth_again else R.string.mcp_oauth_login))
                                    Spacer(Modifier.width(4.dp))
                                    Icon(painterResource(R.drawable.ic_settings_open_external), null, Modifier.size(16.dp))
                                }
                                if (c.authorized) ThetaTextButton(enabled = !busy, onClick = { action { host.mcp.logout(c.id) } }) {
                                    Text(strings.get(R.string.mcp_oauth_logout))
                                }
                            }
                        }
                    }
                }
            }
            if (presets.isNotEmpty()) {
                SettingsSectionTitle(strings.get(R.string.mcp_presets))
                SettingsItemGroup(presets.size) { index ->
                    val p = presets[index]
                    SettingsLink(
                        title = p.name,
                        summary = URI(p.url).host,
                        enabled = canAdd,
                        onClick = { selected = null; preset = p; editing = true },
                    )
                }
            }
        })
        }
    }
}

@Composable
private fun McpEditor(host: ThetaApplication, selected: McpConnectionView?, preset: McpPreset?, replacing: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(selected?.name ?: preset?.name.orEmpty()) }
    var url by remember { mutableStateOf(selected?.url ?: preset?.url.orEmpty()) }
    var routingHint by remember(selected?.id) {
        mutableStateOf(
            selected?.let { host.assistantSettings.current().routingHint(mcpRoutingOwnerKey(it.id)) }.orEmpty(),
        )
    }
    var token by remember { mutableStateOf("") }
    var tokenVisible by remember { mutableStateOf(false) }
    var oauth by remember { mutableStateOf(selected?.usesOAuth() == true || preset?.requiresOAuth() == true) }
    var clientId by remember { mutableStateOf(selected?.oauthClient.orEmpty()) }
    var noAuth by remember { mutableStateOf(selected?.let { !it.hasToken } ?: (preset?.isNoAuth() == true || preset == null)) }
    var apiKey by remember { mutableStateOf(selected?.isApiKey() == true || preset?.isApiKey() == true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    val destination = runCatching { URI(url).host }.getOrNull().orEmpty()
    val canReuse = selected?.hasToken == true && url == selected.url &&
        mcpHeader(apiKey) == selected.header
    SettingsPage(
        onBack = close,
        canGoBack = !busy,
        title = strings.get(if (selected == null) R.string.mcp_create_title else R.string.mcp_edit),
        content = {
            if (replacing) SettingsCard {
                Column(Modifier.padding(LocalThetaThemeTokens.current.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.get(R.string.mcp_replace_notice), color = MaterialTheme.colorScheme.error)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = confirmed, enabled = !busy, role = Role.Checkbox, onValueChange = { confirmed = it }),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ThetaCheckbox(confirmed, onCheckedChange = null, enabled = !busy)
                        Text(strings.get(R.string.mcp_replace_confirm))
                    }
                }
            }
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ThetaTextField(name, { name = it }, enabled = !busy, singleLine = true,
                        label = { Text(strings.get(R.string.mcp_name)) }, modifier = Modifier.fillMaxWidth())
                    ThetaTextField(url, { url = it }, enabled = !busy, singleLine = true,
                        label = { Text(strings.get(R.string.mcp_url)) }, modifier = Modifier.fillMaxWidth())
                    if (destination.isNotBlank()) {
                        Text(
                            strings.get(R.string.mcp_destination, destination),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    ThetaTextField(
                        value = routingHint,
                        onValueChange = { next ->
                            if (next.length <= AssistantPromptLimits.MAX_ROUTING_HINT_CHARS) routingHint = next
                        },
                        enabled = !busy,
                        minLines = 2,
                        maxLines = 4,
                        label = { Text(strings.get(R.string.assistant_routing_hint_label)) },
                        placeholder = { Text(strings.get(R.string.assistant_routing_hint_mcp_placeholder)) },
                        supportingText = { Text(strings.get(R.string.assistant_routing_hint_desc)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            SettingsSectionTitle(strings.get(R.string.mcp_auth_section))
            SettingsCard {
                SettingsRadioGroup {
                    if (!replacing) {
                        SettingsRadioRow(
                            label = strings.get(R.string.mcp_oauth_method),
                            selected = oauth,
                            enabled = !busy,
                            onClick = { oauth = true; noAuth = false; apiKey = false; token = "" },
                        )
                        SettingsCardDivider()
                    }
                    SettingsRadioRow(
                        label = strings.get(R.string.mcp_no_auth),
                        selected = !oauth && noAuth,
                        enabled = !busy,
                        onClick = { oauth = false; noAuth = true; apiKey = false; token = "" },
                    )
                    SettingsCardDivider()
                    SettingsRadioRow(
                        label = strings.get(R.string.mcp_auth_bearer),
                        selected = !oauth && !noAuth && !apiKey,
                        enabled = !busy,
                        onClick = { oauth = false; noAuth = false; apiKey = false },
                    )
                    SettingsCardDivider()
                    SettingsRadioRow(
                        label = strings.get(R.string.mcp_auth_api_key),
                        selected = !oauth && !noAuth && apiKey,
                        enabled = !busy,
                        onClick = { oauth = false; noAuth = false; apiKey = true },
                    )
                }
            }
            if (oauth || !noAuth) SettingsCard {
                Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (oauth) {
                        ThetaTextField(clientId, { clientId = it }, enabled = !busy, singleLine = true,
                            label = { Text(strings.get(R.string.mcp_oauth_client)) }, modifier = Modifier.fillMaxWidth())
                        Text(strings.get(R.string.mcp_oauth_redirect, io.github.bytejuno.thetacore.agent.mcp.MCP_OAUTH_REDIRECT),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!oauth && !noAuth) {
                        ThetaSecretTextField(
                            value = token,
                            onValueChange = { token = it },
                            visible = tokenVisible,
                            onToggleVisible = { tokenVisible = !tokenVisible },
                            toggleDescription = strings.get(if (tokenVisible) R.string.batch_d_hide_secret else R.string.batch_d_show_secret),
                            enabled = !busy,
                            label = { Text(strings.get(R.string.mcp_token)) },
                            supportingText = { Text(strings.get(if (canReuse) R.string.mcp_reuse else R.string.mcp_new_token)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            if (!oauth && selected == null) {
                Text(strings.get(R.string.mcp_save_notice), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SettingsHintText(strings.get(R.string.mcp_notice))
            if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
            if (error) Text(strings.get(if (oauth) R.string.mcp_oauth_failed else R.string.mcp_error), color = MaterialTheme.colorScheme.error)
        },
        actions = {
        ThetaPrimaryButton(
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy && (!replacing || confirmed) && name.isNotBlank() && destination.isNotBlank() && (oauth || noAuth || token.isNotBlank() || canReuse),
            onClick = {
                busy = true; error = false
                scope.launch {
                    try {
                        if (oauth) {
                            val browserUrl = host.mcp.beginLogin(selected?.id, name, url, clientId)
                            val savedId = selected?.id
                                ?: host.mcp.connections.value.lastOrNull { it.name == name.trim() }?.id
                            if (savedId != null) {
                                host.assistantSettings.setRoutingHint(mcpRoutingOwnerKey(savedId), routingHint)
                            }
                            context.openMcpLogin(browserUrl)
                        } else if (replacing) {
                            val savedId = host.mcp.replaceUnreadable(name, url, if (noAuth) "" else token, mcpHeader(apiKey))
                            host.assistantSettings.setRoutingHint(mcpRoutingOwnerKey(savedId), routingHint)
                        } else {
                            val savedId = host.mcp.save(selected?.id, name, url, selected?.enabled ?: false,
                                if (noAuth) "" else token.takeIf { it.isNotEmpty() }, mcpHeader(apiKey))
                            host.assistantSettings.setRoutingHint(mcpRoutingOwnerKey(savedId), routingHint)
                        }
                        close()
                    } catch (c: CancellationException) { throw c }
                    catch (_: Exception) { error = true } finally { busy = false }
                }
            },
        ) { Text(strings.get(if (oauth) R.string.mcp_oauth_login else R.string.mcp_save)) }
    })
}
