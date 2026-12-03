package io.github.bytejuno.thetacore.mcp

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.settings.AddAction
import io.github.bytejuno.thetacore.settings.ItemMenu
import io.github.bytejuno.thetacore.settings.ItemAction
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsHintText
import androidx.compose.ui.res.painterResource
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.McpPreset
import kotlinx.coroutines.*
import java.net.URI

@Composable
internal fun McpScreen(host: ThetaApplication, close: () -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val connections by host.mcp.connections.collectAsState()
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
    if (!editing) SettingsPage(onBack = close, canGoBack = !busy, title = strings.get(R.string.mcp_title),
        headerAction = { if (connections.isNotEmpty()) AddAction(R.string.mcp_add, canAdd, ::startAdd) },
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SettingsHintText(strings.get(R.string.mcp_notice))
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
                if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error || loadFailed) {
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(strings.get(R.string.mcp_error), color = colors.error, style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(enabled = !busy, onClick = { action {
                                    host.mcp.reload(); presets = host.plugins.activeMcpPresets()
                                } }) { Text(strings.get(R.string.mcp_retry)) }
                                if (replacementAllowed) TextButton(enabled = !busy, onClick = {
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
                        message = strings.get(R.string.settings_mcp_empty_hint),
                        actionLabel = strings.get(R.string.mcp_add),
                        actionEnabled = canAdd,
                        onAction = ::startAdd,
                    )
                }
                connections.forEach { c ->
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(c.name, style = MaterialTheme.typography.titleMedium)
                                    Text(URI(c.url).host, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                                ItemMenu(strings.get(R.string.item_actions, c.name), listOf(
                                    ItemAction(R.string.mcp_edit, !busy && !recoveryBlocked) { selected = c; preset = null; editing = true },
                                    ItemAction(R.string.mcp_refresh, !busy && !recoveryBlocked && c.enabled && (c.oauthClient == null || c.authorized)) {
                                        action { host.mcp.refresh(c.id) }
                                    },
                                    ItemAction(R.string.mcp_delete, !busy) { action { host.mcp.delete(c.id) } },
                                ))
                            }
                            Text(strings.get(c.stateText(), c.tools), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                            if (c.authorized) Text(strings.get(R.string.mcp_oauth_connected), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (c.usesOAuth()) {
                                    TextButton(enabled = !busy && !recoveryBlocked, onClick = { action {
                                        context.openMcpLogin(host.mcp.beginLogin(c.id, c.name, c.url, c.oauthClient.orEmpty()))
                                    } }) {
                                        Text(strings.get(if (c.authorized) R.string.mcp_oauth_again else R.string.mcp_oauth_login))
                                        Spacer(Modifier.width(4.dp))
                                        Icon(painterResource(R.drawable.ic_settings_open_external), null, Modifier.size(16.dp))
                                    }
                                    if (c.authorized) TextButton(enabled = !busy, onClick = { action { host.mcp.logout(c.id) } }) {
                                        Text(strings.get(R.string.mcp_oauth_logout))
                                    }
                                }
                                TextButton(enabled = !busy && (!recoveryBlocked || c.enabled), onClick = { action { host.mcp.enable(c.id, !c.enabled) } }) {
                                    Text(strings.get(if (c.enabled) R.string.mcp_disable else R.string.mcp_enable))
                                }
                            }
                        }
                    }
                }
                if (presets.isNotEmpty()) {
                    SettingsSectionTitle(strings.get(R.string.mcp_presets))
                    SettingsCard {
                        presets.forEachIndexed { index, p ->
                            if (index > 0) SettingsCardDivider()
                            TextButton(
                                enabled = canAdd,
                                onClick = { selected = null; preset = p; editing = true },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(strings.get(R.string.mcp_import, p.name, URI(p.url).host), Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        })
    if (editing) McpEditor(host, selected, preset, replacing) { editing = false; replacing = false }
}

@Composable
private fun McpEditor(host: ThetaApplication, selected: McpConnectionView?, preset: McpPreset?, replacing: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(selected?.name ?: preset?.name.orEmpty()) }
    var url by remember { mutableStateOf(selected?.url ?: preset?.url.orEmpty()) }
    var token by remember { mutableStateOf("") }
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
    SettingsPage(onBack = close, canGoBack = !busy, title = strings.get(R.string.mcp_edit), content = {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (replacing) {
                Text(strings.get(R.string.mcp_replace_notice), color = MaterialTheme.colorScheme.error)
                Row { Checkbox(confirmed, { confirmed = it }, enabled = !busy); Text(strings.get(R.string.mcp_replace_confirm)) }
            }
            Text(strings.get(R.string.mcp_destination, destination), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(name, { name = it }, enabled = !busy, label = { Text(strings.get(R.string.mcp_name)) })
            OutlinedTextField(url, { url = it }, enabled = !busy, label = { Text(strings.get(R.string.mcp_url)) })
            if (!replacing) Row {
                Checkbox(oauth, { oauth = it; token = "" }, enabled = !busy)
                Text(strings.get(R.string.mcp_oauth_method))
            }
            if (oauth) {
                OutlinedTextField(clientId, { clientId = it }, enabled = !busy, singleLine = true,
                    label = { Text(strings.get(R.string.mcp_oauth_client)) })
                Text(strings.get(R.string.mcp_oauth_redirect, io.github.bytejuno.thetacore.agent.mcp.MCP_OAUTH_REDIRECT))
            } else Row { Checkbox(noAuth, { noAuth = it; token = "" }, enabled = !busy); Text(strings.get(R.string.mcp_no_auth)) }
            if (!oauth && !noAuth) {
                Row { Checkbox(apiKey, { apiKey = it }, enabled = !busy); Text(strings.get(R.string.mcp_api_key)) }
                OutlinedTextField(token, { token = it }, enabled = !busy, visualTransformation = PasswordVisualTransformation(),
                    label = { Text(strings.get(R.string.mcp_token)) })
                if (canReuse) Text(strings.get(R.string.mcp_reuse))
                else Text(strings.get(R.string.mcp_new_token))
            }
            if (!oauth) Text(strings.get(R.string.mcp_save_notice))
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error) Text(strings.get(if (oauth) R.string.mcp_oauth_failed else R.string.mcp_error), color = MaterialTheme.colorScheme.error)
        }
    }, actions = {
        SettingsHintText(strings.get(R.string.mcp_notice))
        TextButton(enabled = !busy && (!replacing || confirmed) && name.isNotBlank() && destination.isNotBlank() && (oauth || noAuth || token.isNotBlank() || canReuse),
            onClick = {
                busy = true; error = false
                scope.launch {
                    try {
                        if (oauth) context.openMcpLogin(host.mcp.beginLogin(selected?.id, name, url, clientId))
                        else if (replacing) host.mcp.replaceUnreadable(name, url, if (noAuth) "" else token, mcpHeader(apiKey))
                        else host.mcp.save(selected?.id, name, url, selected?.enabled ?: false,
                            if (noAuth) "" else token.takeIf { it.isNotEmpty() }, mcpHeader(apiKey))
                        close()
                    } catch (c: CancellationException) { throw c }
                    catch (_: Exception) { error = true } finally { busy = false }
                }
            }) { Text(strings.get(if (oauth) R.string.mcp_oauth_login else R.string.mcp_save)) }
    })
}
