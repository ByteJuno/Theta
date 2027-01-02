package io.github.bytejuno.thetacore.settings

import android.app.LocaleManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.voice.voicePreference
import io.github.bytejuno.thetacore.voice.voiceStore
import io.github.bytejuno.thetacore.web.SearchBackend
import io.github.bytejuno.thetacore.web.WebRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

@Composable
internal fun settingsSummaries(host: ThetaApplication): Map<SettingsDestination, String> {
    val strings = uiStrings()
    val models by produceState<Pair<UiText?, String?>>(null to null, host) {
        host.providerSettings.revision.collectLatest {
            value = try {
                withContext(Dispatchers.IO) {
                    val catalog = host.providerSettings.readProviderCatalog()
                    val active = catalog.model(catalog.bindings.activeChatModelRef)
                    val providers = when {
                        active != null -> uiText(R.string.settings_provider_active, active.label, catalog.providers.size)
                        catalog.providers.isNotEmpty() -> uiText(R.string.settings_provider_total, catalog.providers.size)
                        else -> null
                    }
                    providers to catalog.model(catalog.bindings.activeImageModelRef)?.label
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { uiText(R.string.chat_provider_read_failed) to null }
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
    val webSearch by produceState<Int?>(null, host) {
        value = try {
            withContext(Dispatchers.IO) {
                when (WebRuntime.settings(host).read().value?.backend ?: SearchBackend.DUCKDUCKGO) {
                    SearchBackend.DUCKDUCKGO -> R.string.settings_web_default_short
                    SearchBackend.SEARXNG -> R.string.settings_web_searxng_short
                    SearchBackend.BRAVE -> R.string.settings_web_brave_short
                    SearchBackend.TAVILY -> R.string.settings_web_tavily_short
                    SearchBackend.DEEPSEEK -> R.string.web_deepseek
                    SearchBackend.CUSTOM -> R.string.web_custom_search
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }
    val automationBook by host.automation.tasks.store.data.collectAsState(initial = null)
    val connections by host.mcp.connections.collectAsState()
    val failed by host.mcp.loadFailed.collectAsState()
    val permissionSummary = deviceAccessSummary(rememberDeviceAccess())
    val quick by host.quickChatModels.choice.collectAsState()
    val remoteState by io.github.bytejuno.thetacore.remote.RemoteControlRuntime.get(host).state.collectAsState()
    val voice = voicePreference(voiceStore())
    val agents by host.builtinSubagents.preferences.collectAsState()
    val titles by host.chatTitles.preferences.collectAsState()
    val prediction by host.inputPredictions.preferences.collectAsState()
    val usageBook by host.usageLedger.state.collectAsState()
    val usagePrices by host.usagePricing.state.collectAsState()
    val todayUsage = remember(usageBook, usagePrices) {
        host.usageLedger.report(io.github.bytejuno.thetacore.usage.UsageRange.TODAY, host.usagePricing, usageBook)
    }
    val pack = LocalLocalePacks.current.selected
    val locales = LocalContext.current.getSystemService(LocaleManager::class.java).applicationLocales
    return buildMap {
        models.first?.let { put(SettingsDestination.PROVIDERS, strings.get(it)) }
        if (!todayUsage.totals.isEmpty) put(
            SettingsDestination.USAGE,
            when {
                todayUsage.costsByCurrency.isNotEmpty() -> strings.get(
                    R.string.usage_summary_today_cost,
                    io.github.bytejuno.thetacore.chat.formatCompactTokens(todayUsage.totals.totalTokens),
                    io.github.bytejuno.thetacore.usage.formatCurrencyList(todayUsage.costsByCurrency),
                )
                else -> strings.get(
                    R.string.usage_summary_today,
                    io.github.bytejuno.thetacore.chat.formatCompactTokens(todayUsage.totals.totalTokens),
                )
            },
        )
        memory?.let { put(SettingsDestination.MEMORY, strings.get(it)) }
        webSearch?.let { put(SettingsDestination.WEB_SEARCH, strings.get(it)) }
        automationBook?.let { book ->
            val enabledCount = book.tasks.count { it.enabled }
            if (enabledCount > 0) put(SettingsDestination.AUTOMATION, strings.get(R.string.settings_automation_summary_enabled, enabledCount))
        }
        if (!failed && connections.isNotEmpty()) put(SettingsDestination.MCP, strings.get(R.string.settings_mcp_ready, connections.count { it.ready }))
        val enabledPluginsCount = host.plugins.plugins.count { it.enabled } + host.plugins.dataInventory.count { it.state.enabled }
        if (enabledPluginsCount > 0) put(SettingsDestination.PLUGINS, strings.get(R.string.settings_plugins_summary_enabled, enabledPluginsCount))
        put(SettingsDestination.DEVICE_PERMISSIONS, permissionSummary)
        quick.model?.let { put(SettingsDestination.FLOATING_PROGRESS, strings.get(R.string.quick_model_queued, it.modelId)) }
        put(SettingsDestination.CHAT_TITLES, if (!titles.enabled) strings.get(R.string.subagents_disabled)
            else strings.get(R.string.titles_summary, titles.model?.modelId ?: strings.get(R.string.subagents_follow), titles.length))
        put(SettingsDestination.INPUT_PREDICTION, if (!prediction.enabled) strings.get(R.string.subagents_disabled)
            else prediction.model?.modelId ?: strings.get(R.string.subagents_follow))
        put(SettingsDestination.SUBAGENTS, if (agents.enabled) strings.get(R.string.subagents_summary, agents.parallel, agents.steps)
            else strings.get(R.string.subagents_disabled))
        models.second?.let { put(SettingsDestination.IMAGE_GENERATION, it) }
        if (remoteState.running) put(SettingsDestination.REMOTE_CONTROL, strings.get(R.string.remote_ctrl_summary_on, remoteState.config.port))
        val languageSummary = pack?.locale?.getDisplayName(pack.locale) ?: if (locales.isEmpty) {
            strings.get(R.string.settings_language_follow_resolved, strings.get(R.string.system_settings_language_name))
        } else {
            val chosen = locales[0]
            if (hostLanguageTag(chosen) == TRADITIONAL_CHINESE) strings.get(R.string.language_zh_hant)
            else if (chosen.language == java.util.Locale.CHINESE.language) strings.get(R.string.language_zh)
            else chosen.getDisplayName(chosen)
        }
        put(SettingsDestination.LANGUAGE, languageSummary)
        voice?.let { put(SettingsDestination.VOICE, strings.get(if (it.enabled) R.string.settings_voice_read_on else R.string.settings_voice_read_off)) }
    }
}
