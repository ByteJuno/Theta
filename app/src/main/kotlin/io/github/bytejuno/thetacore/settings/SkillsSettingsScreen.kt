package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.plugin.PluginPromptData
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SkillsSettingsScreen(host: ThetaApplication, back: () -> Unit, onPlugins: (() -> Unit)?) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    var data by remember { mutableStateOf(PluginPromptData()) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(host, refresh) {
        loading = true
        failed = false
        try { data = host.plugins.activePromptData() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    SettingsPage(strings.get(R.string.skills_title), back, headerAction = {
        SettingsHeaderTextAction(label = strings.get(R.string.settings_persona_refresh),
            enabled = !loading, onClick = { refresh++ })
    }) {
        if (loading) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (failed || data.errors.isNotEmpty()) {
            SettingsHintText(strings.get(R.string.skills_failed))
        }
        SettingsSectionTitle(strings.get(R.string.settings_skills))
        if ((!loading && !failed) || data.skills.isNotEmpty()) SettingsCard {
            if (!loading) {
                Text(
                    strings.get(R.string.settings_skills_empty),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            data.skills.forEachIndexed { index, skill ->
                if (index > 0) SettingsCardDivider()
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(skill.name, style = MaterialTheme.typography.titleSmall)
                    Text(skill.id.substringBefore('/'), style = MaterialTheme.typography.labelSmall, color = colors.primary)
                    Text(skill.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
        if (onPlugins == null) SettingsHintText(strings.get(R.string.settings_skills_detail))
        if (onPlugins != null) {
            SettingsCard {
                SettingsLink(strings.get(R.string.settings_open_extensions),
                    summary = strings.get(R.string.settings_skills_detail), onClick = onPlugins)
            }
        }
    }
}
