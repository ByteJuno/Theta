package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val failed = state in setOf(R.string.chat_tool_failed, R.string.chat_tool_unknown, R.string.chat_tool_rejected)
    val foreground = if (failed) colors.onErrorContainer else tokens.onCapsule
    Surface(
        onClick = expand,
        shape = tokens.statusShape,
        color = if (failed) colors.errorContainer else tokens.capsuleContainer,
        contentColor = foreground,
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state == R.string.chat_tool_running) {
                CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp, color = colors.primary)
            } else {
                // The localized state label carries meaning without relying on a color dot.
                Icon(painterResource(R.drawable.ic_chat_task), null, Modifier.size(15.dp), tint = foreground)
            }
            Text(
                uiStrings().get(R.string.chat_tool_capsule, title, uiStrings().get(state)),
                style = MaterialTheme.typography.labelMedium,
                maxLines = if (LocalDensity.current.fontScale > 1f) 2 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(painterResource(R.drawable.ic_settings_chevron), null, Modifier.size(14.dp), tint = foreground)
        }
    }
}
