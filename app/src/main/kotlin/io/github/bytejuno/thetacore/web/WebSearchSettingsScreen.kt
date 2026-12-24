package io.github.bytejuno.thetacore.web

import io.github.bytejuno.thetacore.settings.SettingsHintText
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.VisualTransformation
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.browser.BrowserRuntime
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsHeaderTextAction
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun WebSearchSettingsScreen(close: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { WebRuntime.settings(context) }
    WebSearchSettingsScreen(store, close)
}

@Composable
internal fun WebSearchSettingsScreen(store: WebSearchSettingsStore, close: () -> Unit) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var unreadable by remember { mutableStateOf(false) }
    var backend by remember { mutableStateOf(SearchBackend.DUCKDUCKGO) }
    var endpoint by remember { mutableStateOf("") }
    // Never persist an API key in saved instance state or display an existing key in cleartext.
    var key by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var original by remember { mutableStateOf<WebSearchSettings?>(null) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var confirmReplace by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(store) {
        val loaded = withContext(Dispatchers.IO) { store.read() }
        original = loaded.value; unreadable = loaded.unreadable
        loaded.value?.let { backend = it.backend; endpoint = if (it.backend == SearchBackend.SEARXNG) it.endpoint else "" }
        loading = false
    }
    fun save(clear: Boolean = false, replacement: Boolean = false) {
        busy = true; notice = null
        scope.launch {
            try {
                val secret = key.ifBlank { original?.takeIf { it.backend == backend }?.key.orEmpty() }
                val next = if (clear) null else when (backend) {
                    SearchBackend.DUCKDUCKGO -> null
                    SearchBackend.SEARXNG -> WebSearchSettings(backend, endpoint.trim(), "")
                    SearchBackend.BRAVE -> WebSearchSettings(backend, WebSearchSettings.BRAVE_ENDPOINT, secret)
                    SearchBackend.TAVILY -> WebSearchSettings(backend, WebSearchSettings.TAVILY_ENDPOINT, secret)
                }
                withContext(Dispatchers.IO) { store.save(next, replacement) }
                original = next; unreadable = false; key = ""
                if (next == null) {
                    endpoint = ""
                    backend = SearchBackend.DUCKDUCKGO
                }
                notice = if (clear) R.string.web_cleared else R.string.web_saved
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { notice = R.string.web_save_error }
            finally { busy = false }
        }
    }
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val browser = remember(context) { BrowserRuntime.get(context).controller }
    val page by browser.state.collectAsState()
    SettingsPage(strings.get(R.string.web_title), close, canGoBack = !busy, headerAction = {
        SettingsHeaderTextAction(
            label = strings.get(R.string.browser_read_title),
            enabled = !busy && !page.recoverySuspended && !page.clearingData,
            emphasized = true,
        ) { browser.showFromSettings() }
    }) {
        if (loading || busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        val activeBackendName = strings.get(when (original?.backend ?: SearchBackend.DUCKDUCKGO) {
            SearchBackend.DUCKDUCKGO -> R.string.settings_web_default_short
            SearchBackend.SEARXNG -> R.string.settings_web_searxng_short
            SearchBackend.BRAVE -> R.string.settings_web_brave_short
            SearchBackend.TAVILY -> R.string.settings_web_tavily_short
        })
        if (!loading && !unreadable) {
            SettingsHintText(strings.get(R.string.web_active_label, activeBackendName))
        }
        if (unreadable) {
            SettingsCard {
                Text(
                    strings.get(R.string.web_unreadable),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                )
            }
        }
        SettingsSectionTitle(strings.get(R.string.batch_d_web_backend))
        SettingsCard {
            SearchBackend.entries.forEachIndexed { index, option ->
                SettingsRadioRow(
                    label = strings.get(when (option) {
                        SearchBackend.DUCKDUCKGO -> R.string.web_default
                        SearchBackend.SEARXNG -> R.string.web_searxng
                        SearchBackend.BRAVE -> R.string.web_brave
                        SearchBackend.TAVILY -> R.string.web_tavily
                    }),
                    subtitle = strings.get(when (option) {
                        SearchBackend.DUCKDUCKGO -> R.string.web_default_subtitle
                        SearchBackend.SEARXNG -> R.string.web_searxng_subtitle
                        SearchBackend.BRAVE -> R.string.web_brave_subtitle
                        SearchBackend.TAVILY -> R.string.web_tavily_subtitle
                    }),
                    selected = backend == option,
                    enabled = !loading && !busy,
                    onClick = { backend = option; key = "" },
                )
                if (index < SearchBackend.entries.lastIndex) SettingsCardDivider()
            }
        }
        SettingsSectionTitle(strings.get(R.string.batch_d_web_configuration))
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (backend == SearchBackend.DUCKDUCKGO) Text(
                    strings.get(R.string.web_default_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                ) else if (backend == SearchBackend.SEARXNG) ThetaTextField(
                    value = endpoint,
                    onValueChange = { if (it.length <= 8192) endpoint = it },
                    enabled = !busy && !loading,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.get(R.string.web_endpoint)) },
                    supportingText = {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(strings.get(R.string.system_settings_search_endpoint_help))
                            Text(strings.get(R.string.system_settings_search_endpoint_example))
                        }
                    },
                    singleLine = true,
                )
                else ThetaTextField(
                    value = key,
                    onValueChange = { if (it.length <= 4096) key = it },
                    enabled = !busy && !loading,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.get(R.string.web_key)) },
                    visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = { ThetaIconButton(onClick = { keyVisible = !keyVisible }) {
                        Icon(painterResource(if (keyVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
                            strings.get(if (keyVisible) R.string.provider_key_hide else R.string.provider_key_show))
                    } },
                    supportingText = {
                        Text(strings.get(if (original?.backend == backend && !unreadable) R.string.web_keep_key else R.string.web_key_hint))
                    },
                    singleLine = true,
                )
                notice?.let {
                    Text(
                        strings.get(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (it == R.string.web_save_error) colors.error else colors.primary,
                    )
                }
                Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ThetaPrimaryButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && !loading,
                        onClick = { if (unreadable) confirmReplace = true else save() },
                    ) { Text(strings.get(R.string.web_save)) }
                    ThetaSecondaryButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = (original != null || unreadable) && !busy && !loading,
                        onClick = { confirmClear = true },
                        cornerRadius = thetaCorner(Corner.TILE),
                    ) { Text(strings.get(R.string.web_restore_default)) }
                }
            }
        }
        SettingsHintText(strings.get(R.string.web_notice))
    }
    if (confirmReplace || confirmClear) ThetaConfirmDialog(
        title = strings.get(if (confirmClear) R.string.web_restore_default else R.string.web_replace),
        message = strings.get(R.string.web_replace_notice),
        confirmLabel = strings.get(R.string.web_confirm),
        dismissLabel = strings.get(R.string.web_cancel),
        destructive = confirmClear,
        onConfirm = {
            val clear = confirmClear; confirmClear = false; confirmReplace = false; save(clear, replacement = true)
        },
        onDismiss = { confirmReplace = false; confirmClear = false },
    )
}
