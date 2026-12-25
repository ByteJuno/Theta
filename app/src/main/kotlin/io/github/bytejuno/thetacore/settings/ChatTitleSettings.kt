package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.ChatTitles
import io.github.bytejuno.thetacore.chat.TitlePreferences
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.provider.reasoningChoices
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun ChatTitleSettingsScreen(host: ThetaApplication, back: () -> Unit, manage: () -> Unit) {
    WithChatCatalog(host) { models, failed, retry ->
        ChatTitleSettings(host.chatTitles, models, back, manage, failed, retry)
    }
}

@Composable
internal fun ChatTitleSettings(runtime: ChatTitles, models: ProviderCatalog?, back: () -> Unit,
    manage: () -> Unit, failed: Boolean = false, retry: () -> Unit = {}) {
    val strings = uiStrings()
    val config by runtime.preferences.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun change(next: TitlePreferences) {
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
    SettingsPage(
        title = strings.get(R.string.titles_page),
        onBack = back,
        canGoBack = !busy,
        headerAction = {
            if (config != TitlePreferences()) {
                SettingsHeaderTextAction(
                    label = strings.get(R.string.subagents_reset),
                    enabled = !busy,
                ) { change(TitlePreferences()) }
            }
        },
    ) {
        if (error) Text(strings.get(R.string.subagents_failed), color = MaterialTheme.colorScheme.error)
        SettingsCard {
            SettingsSwitchRow(strings.get(R.string.titles_enabled), config.enabled, { change(config.copy(enabled = it)) },
                subtitle = strings.get(R.string.titles_hint), enabled = !busy)
        }
        if (config.enabled) {
            TaskModelCard(strings.get(R.string.titles_model), models, failed, busy, config.model, config.reasoning,
                manage, retry, automatic = TitlePreferences.AUTO_EFFORT, onModel = { ref, catalog ->
                    val level = config.reasoning
                    change(config.copy(model = ref, reasoning = if (level == null || level in catalog.reasoningChoices(ref))
                        level else TitlePreferences.AUTO_EFFORT))
                }, onReasoning = { change(config.copy(reasoning = it)) })
            SettingsSectionTitle(strings.get(R.string.titles_content))
            SettingsCard {
                SettingsOptions(strings.get(R.string.titles_length), listOf(12, 24, 40), config.length, !busy,
                    { strings.get(R.string.titles_count, it) }) { change(config.copy(length = it)) }
                SettingsCardDivider()
                SettingsSwitchRow(strings.get(R.string.titles_reply), config.includeReply,
                    { change(config.copy(includeReply = it)) }, subtitle = strings.get(R.string.titles_reply_hint), enabled = !busy)
            }
        }
        SettingsHintText(strings.get(R.string.titles_note))
        SettingsHintText(strings.get(R.string.titles_manual))
    }
}
