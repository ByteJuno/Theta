package io.github.bytejuno.thetacore.settings

import android.app.LocaleManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import io.github.bytejuno.thetacore.voice.voicePreference
import io.github.bytejuno.thetacore.voice.voiceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

@Composable
internal fun settingsSummaries(host: ThetaApplication): Map<SettingsDestination, String> {
    val strings = uiStrings()
    val providers by produceState<UiText?>(null, host) {
        host.providerSettings.revision.collectLatest {
            value = try {
                withContext(Dispatchers.IO) {
                    val catalog = host.providerSettings.readProviderCatalog()
                    val active = catalog.model(catalog.bindings.activeChatModelRef)
                    if (active == null) uiText(R.string.settings_provider_total, catalog.providers.size)
                    else uiText(R.string.settings_provider_active, active.label, catalog.providers.size)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { uiText(R.string.chat_provider_read_failed) }
        }
    }
    val memory by produceState<UiText?>(null, host) {
        try {
            val store = requireNotNull(host.hostTools().sessionStore).memories
            store.changes.collectLatest {
                value = withContext(Dispatchers.IO) {
                    uiText(if (store.enabled()) R.string.settings_memory_on else R.string.settings_memory_off, store.usage().count)
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { value = uiText(R.string.memory_storage_error) }
    }
    val connections by host.mcp.connections.collectAsState()
    val failed by host.mcp.loadFailed.collectAsState()
    val root by RootRuntime.readiness.collectAsState()
    val accessibility by ThetaAccessibilityService.readiness.collectAsState()
    val voice = voicePreference(voiceStore())
    val pack = LocalLocalePacks.current.selected
    val locales = LocalContext.current.getSystemService(LocaleManager::class.java).applicationLocales
    return buildMap {
        providers?.let { put(SettingsDestination.PROVIDERS, strings.get(it)) }
        memory?.let { put(SettingsDestination.MEMORY, strings.get(it)) }
        if (!failed) put(SettingsDestination.MCP, strings.get(R.string.settings_mcp_ready, connections.count { it.ready }))
        put(SettingsDestination.DEVICE_PERMISSIONS, strings.get(DevicePermissionsStatus(root, accessibility, null).control.label))
        put(SettingsDestination.LANGUAGE, pack?.locale?.getDisplayName(pack.locale) ?: if (locales.isEmpty)
            strings.get(R.string.language_system) else locales[0].getDisplayName(locales[0]))
        voice?.let { put(SettingsDestination.VOICE, strings.get(if (it.enabled) R.string.settings_on else R.string.settings_off)) }
    }
}
