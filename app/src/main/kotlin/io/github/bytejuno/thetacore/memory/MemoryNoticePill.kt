package io.github.bytejuno.thetacore.memory

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.luminance
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import kotlinx.coroutines.*

private const val MEMORY_NOTICE_AUTO_DISMISS_MS = 6_000L

@Composable
internal fun MemoryNoticePill(host: ThetaApplication, sessionId: String?, open: () -> Unit) {
    val events by host.memoryNotices.events.collectAsState()
    val notice = events.lastOrNull { it.sessionId == sessionId } ?: return
    val strings = uiStrings(); val scope = rememberCoroutineScope()
    var busy by remember(notice.id) { mutableStateOf(false) }
    var failed by remember(notice.id) { mutableStateOf(false) }
    LaunchedEffect(notice.id, busy, failed) {
        if (!busy && !failed) {
            delay(MEMORY_NOTICE_AUTO_DISMISS_MS)
            host.memoryNotices.dismiss(notice.id)
        }
    }
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val background = (if (isDark) colors.surfaceContainerHigh else colors.secondaryContainer).copy(alpha = 0.92f)
    val foreground = if (!tokens.hyper && !isDark) colors.onSecondaryContainer else colors.onSurfaceVariant
    val borderColor = colors.outlineVariant.copy(alpha = 0.30f)
    val content: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(if (notice.preview.isBlank()) strings.get(notice.label) else strings.get(R.string.memory_notice_preview, strings.get(notice.label), notice.preview),
                Modifier.weight(1f).clickable(onClick = open).padding(vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                strings.get(R.string.memory_undo),
                style = MaterialTheme.typography.labelMedium,
                color = if (!busy) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.clip(thetaShape(Corner.TAG))
                    .clickable(enabled = !busy, role = Role.Button) {
                        busy = true
                        scope.launch {
                            try { failed = !withContext(Dispatchers.IO) {
                                host.memoryNotices.undo(notice.id, requireNotNull(host.hostTools().sessionStore).memories)
                            } }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { failed = true }
                            finally { busy = false }
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
            Text(
                strings.get(R.string.memory_dismiss),
                style = MaterialTheme.typography.labelMedium,
                color = if (!busy) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.clip(thetaShape(Corner.TAG))
                    .clickable(enabled = !busy, role = Role.Button) { host.memoryNotices.dismiss(notice.id) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
        if (failed) Text(strings.get(R.string.memory_undo_failed), style = MaterialTheme.typography.bodySmall, color = colors.error)
    }
    val modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(MemoryUiKeys.NOTICE)
    if (tokens.hyper) {
        WithSafeSquircle {
            Column(
                modifier.squircleSurface(color = background, cornerRadius = thetaCorner(Corner.TILE))
                    .squircleBorder(0.5.dp, borderColor, cornerRadius = thetaCorner(Corner.TILE))
                    .padding(horizontal = 12.dp, vertical = 3.dp),
                content = { content() },
            )
        }
    } else {
        Surface(modifier, shape = CircleShape, color = background, border = BorderStroke(0.5.dp, borderColor)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 3.dp), content = { content() })
        }
    }
}
