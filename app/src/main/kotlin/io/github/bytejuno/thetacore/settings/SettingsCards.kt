package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens

@Composable
internal fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = tokens.cardShape,
        color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
        border = BorderStroke(0.7.dp, colors.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Column(content = content)
    }
}

@Composable
internal fun SettingsLink(
    title: String,
    summary: String?,
    icon: Int? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 58.dp).padding(horizontal = tokens.pageInset, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.primaryContainer.copy(alpha = 0.62f),
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(icon), null, Modifier.size(19.dp), tint = colors.primary)
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (summary != null) Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        if (enabled) Icon(
            painterResource(R.drawable.ic_settings_chevron),
            null,
            Modifier.size(16.dp),
            tint = colors.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}
