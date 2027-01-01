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

@Composable
internal fun SkillsSettingsScreen(host: ThetaApplication, back: () -> Unit, onPlugins: (() -> Unit)?) {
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
    SkillsSettingsContent(data, loading, failed, back, onPlugins) { refresh++ }
}

@Composable
internal fun SkillsSettingsContent(data: PluginPromptData, loading: Boolean, failed: Boolean,
    back: () -> Unit, onPlugins: (() -> Unit)?, refresh: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    SettingsPage(strings.get(R.string.skills_title), back, headerAction = {
        SettingsRefreshAction(label = strings.get(R.string.settings_persona_refresh),
            enabled = !loading, onClick = refresh)
    }) {
        if (loading) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (failed || data.errors.isNotEmpty()) {
            SettingsHintText(strings.get(R.string.skills_failed))
        } else if (!loading && data.skills.isEmpty()) {
            SettingsHintText(strings.get(R.string.settings_skills_empty))
        }
        for (skill in data.skills) {
            Column(Modifier.fillMaxWidth().padding(horizontal = LocalThetaThemeTokens.current.pageInset, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(skill.name, style = MaterialTheme.typography.titleSmall)
                Text(skill.id.substringBefore('/'), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                if (skill.description.isNotBlank() && skill.description.trim() != skill.name.trim()) {
                    Text(skill.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
        if (onPlugins != null) SettingsLink(strings.get(R.string.settings_open_extensions), summary = null, onClick = onPlugins)
    }
}
