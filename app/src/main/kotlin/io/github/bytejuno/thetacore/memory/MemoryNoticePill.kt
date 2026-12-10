package io.github.bytejuno.thetacore.memory

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.luminance
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import top.yukonga.miuix.kmp.squircle.squircleSurface
import kotlinx.coroutines.*

@Composable
internal fun MemoryNoticePill(host: ThetaApplication, sessionId: String?, open: () -> Unit) {
    val events by host.memoryNotices.events.collectAsState()
    val notice = events.lastOrNull { it.sessionId == sessionId } ?: return
    val strings = uiStrings(); val scope = rememberCoroutineScope()
    var busy by remember(notice.id) { mutableStateOf(false) }
    var failed by remember(notice.id) { mutableStateOf(false) }
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val background = if (isDark) colors.surfaceContainerHigh else colors.secondaryContainer
    val foreground = if (!tokens.hyper && !isDark) colors.onSecondaryContainer else colors.onSurfaceVariant
    val content: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (notice.preview.isBlank()) strings.get(notice.label) else strings.get(R.string.memory_notice_preview, strings.get(notice.label), notice.preview),
                Modifier.weight(1f).clickable(onClick = open), style = MaterialTheme.typography.labelMedium,
                color = foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    try { failed = !withContext(Dispatchers.IO) {
                        host.memoryNotices.undo(notice.id, requireNotNull(host.hostTools().sessionStore).memories)
                    } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { failed = true }
                    finally { busy = false }
                }
            }) { Text(strings.get(R.string.memory_undo)) }
            TextButton(enabled = !busy, onClick = { host.memoryNotices.dismiss(notice.id) }) { Text(strings.get(R.string.memory_dismiss)) }
        }
        if (failed) Text(strings.get(R.string.memory_undo_failed), style = MaterialTheme.typography.bodySmall, color = colors.error)
    }
    val modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(MemoryUiKeys.NOTICE)
    if (tokens.hyper) {
        WithSafeSquircle {
            Column(modifier.squircleSurface(color = background, cornerRadius = tokens.cardCorner).padding(horizontal = 12.dp, vertical = 4.dp), content = { content() })
        }
    } else {
        Surface(modifier, shape = CircleShape, color = background) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), content = { content() })
        }
    }
}
