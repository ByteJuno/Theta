package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ChatToolPill(title: String, state: Int, expand: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container = colors.surfaceContainerHigh
    val dark = container.luminance() < 0.5f
    Surface(onClick = expand, shape = LocalThetaThemeTokens.current.capsule,
        color = container, contentColor = colors.onSurface) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state == R.string.chat_tool_running) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            } else {
                val tint = when (state) {
                    R.string.chat_tool_complete -> if (dark) Color(0xFF81D89B) else Color(0xFF23673A)
                    R.string.chat_tool_approval -> if (dark) Color(0xFFFFC457) else Color(0xFF875900)
                    R.string.chat_tool_failed, R.string.chat_tool_unknown, R.string.chat_tool_rejected -> colors.error
                    else -> colors.onSurfaceVariant
                }
                Spacer(Modifier.size(10.dp).background(tint, CircleShape))
            }
            Text(uiStrings().get(R.string.chat_tool_capsule, title, uiStrings().get(state)),
                style = MaterialTheme.typography.labelLarge,
                maxLines = if (LocalDensity.current.fontScale > 1f) 2 else 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
