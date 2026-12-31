package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaLeadingIcon
import io.github.bytejuno.thetacore.ui.theme.ThetaRowArrow
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun PluginLinkRow(title: String, icon: Int, summary: String? = null, onClick: () -> Unit) {
    PluginActionRow(title, icon, summary = summary, onClick = onClick) { ThetaRowArrow() }
}

@Composable
internal fun PluginDisclosureRow(title: String, icon: Int, expanded: Boolean, onClick: () -> Unit) {
    val strings = uiStrings()
    val state = strings.get(if (expanded) R.string.plugins_expanded else R.string.plugins_collapsed)
    PluginActionRow(title, icon, modifier = Modifier.semantics { stateDescription = state }, onClick = onClick) {
        ThetaExpandChevron(expanded)
    }
}

@Composable
private fun PluginActionRow(
    title: String,
    icon: Int,
    modifier: Modifier = Modifier,
    summary: String? = null,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThetaLeadingIcon(icon, tint = colors.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface, fontWeight = FontWeight.SemiBold)
            if (!summary.isNullOrBlank()) {
                Text(summary, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        trailing()
    }
}

@Composable
internal fun PluginEmptyState(
    icon: Int,
    title: String,
    message: String? = null,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 440.dp).padding(horizontal = 16.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThetaLeadingIcon(icon, tint = colors.primary)
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        if (!message.isNullOrBlank()) {
            Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (actionLabel != null && onAction != null) {
            ThetaTonalButton(onClick = onAction, enabled = actionEnabled) { Text(actionLabel, textAlign = TextAlign.Center) }
        }
    }
}
