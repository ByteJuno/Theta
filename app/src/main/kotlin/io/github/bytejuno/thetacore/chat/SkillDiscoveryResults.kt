package io.github.bytejuno.thetacore.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.plugin.GitHubSkillChoice
import io.github.bytejuno.thetacore.plugin.SKILL_CATALOG
import io.github.bytejuno.thetacore.plugin.SKILL_INSPECT
import io.github.bytejuno.thetacore.plugin.githubSkillChoices
import io.github.bytejuno.thetacore.ui.plugins.SkillImportDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun SkillDiscoveryResults(key: String?, text: String?) {
    if ((key != SKILL_CATALOG && key != SKILL_INSPECT) || text == null) return
    val app = LocalContext.current.applicationContext as? ThetaApplication ?: return
    val choices = remember(text) { githubSkillChoices(text) }
    if (choices.isEmpty()) return
    val strings = uiStrings()
    var selected by remember(text) { mutableStateOf<GitHubSkillChoice?>(null) }
    var installed by remember(text) { mutableStateOf<String?>(null) }
    Text(strings.get(R.string.skill_discovery_select, choices.first().commit.take(12)),
        style = MaterialTheme.typography.labelLarge)
    choices.forEach { choice ->
        ThetaTextButton(onClick = { selected = choice }) { Text(choice.label) }
    }
    installed?.let { Text(strings.get(R.string.skill_import_installed, it)) }
    selected?.let { choice ->
        key(choice) {
            SkillImportDialog(
                manager = app.plugins,
                selection = choice,
                onDismiss = { selected = null },
                onInstalled = { installed = it; selected = null },
            )
        }
    }
}
