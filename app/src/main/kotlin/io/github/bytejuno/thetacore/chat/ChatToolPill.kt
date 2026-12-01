package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ChatToolPill(title: String, state: Int, expand: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val dark = colors.surface.luminance() < 0.5f
    val container = if (dark) colors.surfaceContainer else colors.surfaceContainerLowest
    Surface(
        onClick = expand,
        shape = RoundedCornerShape((14 * tokens.cornerScale).dp),
        color = container,
        contentColor = colors.onSurface,
        border = BorderStroke(0.8.dp, colors.outlineVariant.copy(alpha = 0.75f)),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state == R.string.chat_tool_running) {
                CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp, color = colors.primary)
            } else {
                val tint = when (state) {
                    R.string.chat_tool_complete -> if (dark) Color(0xFF7DD99A) else Color(0xFF1F7A45)
                    R.string.chat_tool_approval -> if (dark) Color(0xFFFFC457) else Color(0xFFA16207)
                    R.string.chat_tool_failed, R.string.chat_tool_unknown, R.string.chat_tool_rejected -> colors.error
                    else -> colors.onSurfaceVariant
                }
                Spacer(Modifier.size(8.dp).background(tint, CircleShape))
            }
            Text(
                uiStrings().get(R.string.chat_tool_capsule, title, uiStrings().get(state)),
                style = MaterialTheme.typography.labelMedium,
                maxLines = if (LocalDensity.current.fontScale > 1f) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(painterResource(R.drawable.ic_settings_chevron), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
        }
    }
}
