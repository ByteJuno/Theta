package io.github.bytejuno.thetacore.settings

import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.overlay.QuickModelSettings
import io.github.bytejuno.thetacore.screen.ScreenFeatures
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ScreenOptions(host: ThetaApplication, manage: () -> Unit) {
    val strings = uiStrings()
    val features = remember(host) { ScreenFeatures(host) }
    var readText by remember { mutableStateOf(features.ocrEnabled()) }
    var skills by remember { mutableStateOf(features.skillsEnabled()) }
    SettingsCard {
        SettingsSwitchRow(strings.get(R.string.screen_local_text), readText, {
            features.enableOcr(it)
            readText = it
        }, strings.get(R.string.screen_local_text_hint))
        SettingsCardDivider()
        SettingsSwitchRow(strings.get(R.string.screen_recipes), skills, {
            features.enableSkills(it)
            skills = it
        }, strings.get(R.string.screen_recipes_hint))
    }
    val session by host.chat.state.collectAsState()
    WithChatCatalog(host, session.sessionId) { models, failed, retry ->
        QuickModelSettings(host.screenChatModels, models, failed, retry, manage, screenTask = true)
    }
}
