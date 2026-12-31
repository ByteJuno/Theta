package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.R

/** Secondary settings with a single accessible disclosure and an in-place transition. */
@Composable
internal fun SettingsDisclosure(
    title: String,
    summary: String? = null,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val strings = uiStrings()
    val description = strings.get(if (expanded) R.string.settings_section_expanded else R.string.settings_section_collapsed)
    val modifier = Modifier.semantics { stateDescription = description }
    val toggle = { expanded = !expanded }
    val trailing: @Composable () -> Unit = { ThetaExpandChevron(expanded) }
    if (LocalThetaThemeTokens.current.hyper) {
        MiuixLink(title, summary, null, enabled, modifier = modifier, trailingContent = trailing, onClick = toggle)
    } else {
        Md3Link(title, summary, enabled = enabled, modifier = modifier, trailingContent = trailing, onClick = toggle)
    }
    ThetaExpandable(expanded, spacing = 10.dp, content = content)
}
