package io.github.bytejuno.thetacore.terminal

import android.content.ClipboardManager
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.TerminalSessionInfo
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay

@Composable
internal fun ColumnScope.InteractiveTerminal(
    pty: PtySession, current: TerminalSessionInfo, tabs: List<TerminalSessionInfo>, busy: Boolean,
    rerun: (() -> Unit)?, switch: (String) -> Unit, create: () -> Unit, close: () -> Unit,
) {
    val strings = uiStrings()
    val context = LocalContext.current
    val controlShape = thetaShape(Corner.CONTROL)
    var revision by remember(pty) { mutableIntStateOf(0) }
    val screen = remember(pty, revision) { pty.screen ?: PtyScreen(context, pty).also { pty.screen = it } }
    var ctrl by remember(screen) { mutableStateOf(false) }
    var alt by remember(screen) { mutableStateOf(false) }
    var overflow by remember(screen) { mutableStateOf(false) }
    var ready by remember(screen) { mutableStateOf(false) }
    var lost by remember(screen) { mutableStateOf(false) }
    LaunchedEffect(screen, ready) { if (!ready) { delay(12000); lost = true } }
    LaunchedEffect(overflow) { if (overflow) { delay(3500); overflow = false } }
    val tabState = rememberLazyListState()
    LaunchedEffect(current.sessionId, tabs.size) {
        val index = tabs.indexOfFirst { it.sessionId == current.sessionId }
        if (index >= 0) tabState.scrollToItem(index)
    }
    Column(Modifier.fillMaxWidth().weight(1f).imePadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            LazyRow(Modifier.weight(1f), state = tabState, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                itemsIndexed(tabs, key = { _, session -> session.sessionId }) { i, session ->
                    val active = session.sessionId == current.sessionId
                    val name = session.label ?: strings.terminalModeLabel(session.mode)
                    val label = strings.get(R.string.pty_tab_name, name, i + 1)
                    val description = strings.get(R.string.console_detail, label, sessionStatus(session))
                    val colors = MaterialTheme.colorScheme
                    Text(label, style = MaterialTheme.typography.labelLarge,
                        color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 172.dp).clip(controlShape)
                            .background(if (active) colors.secondaryContainer else Color.Transparent)
                            .clickable(enabled = !busy) { switch(session.sessionId) }
                            .semantics { contentDescription = description }.padding(horizontal = 12.dp, vertical = 10.dp))
                }
            }
            val newTab = strings.get(R.string.console_fresh)
            ThetaTextButton(create, Modifier.semantics { contentDescription = newTab }, enabled = !busy,
                contentPadding = PaddingValues(4.dp)) { Text(strings.get(R.string.pty_new_tab), style = MaterialTheme.typography.titleLarge) }
            ThetaTextButton(close, enabled = !busy, contentPadding = PaddingValues(4.dp)) {
                Text(strings.get(if (current.running) R.string.console_stop else R.string.console_remove))
            }
        }
        if (overflow) Text(strings.get(R.string.pty_overflow), color = MaterialTheme.colorScheme.error)
        Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF10151E))) {
            if (lost) {
                ThetaTextButton({ screen.discard(); revision++ }, Modifier.align(Alignment.Center), contentColor = Color.White) {
                    Text(strings.get(R.string.pty_retry))
                }
            } else key(screen) {
                AndroidView(factory = { ctx ->
                    FrameLayout(ctx).also { parent ->
                        screen.attach(parent) { event ->
                            when (event) {
                                PtyEvent.CLEAR -> { ctrl = false; alt = false }
                                PtyEvent.OVERFLOW -> overflow = true
                                PtyEvent.READY -> ready = true
                                PtyEvent.LOST -> lost = true
                            }
                        }
                    }
                }, modifier = Modifier.fillMaxSize(), onRelease = { screen.detach(it) })
            }
        }
        if (current.running) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                ptyKeys.forEach { (id, code) ->
                    val active = (id == R.string.pty_ctrl && ctrl) || (id == R.string.pty_alt && alt)
                    val colors = MaterialTheme.colorScheme
                    Box(Modifier.height(42.dp).widthIn(min = 40.dp).clip(controlShape)
                        .background(if (active) colors.primary else colors.surfaceContainerHigh)
                        .clickable(enabled = ready && !lost) {
                            if (id == R.string.pty_ctrl || id == R.string.pty_alt) {
                                if (id == R.string.pty_ctrl) ctrl = !ctrl else alt = !alt
                                screen.modifiers(ctrl, alt)
                            } else screen.send(code)
                        }.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                        Text(strings.get(id), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
                            color = if (active) colors.onPrimary else colors.onSurface)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            if (current.running) {
                ThetaTextButton(screen::keyboard, enabled = ready && !lost) { Text(strings.get(R.string.pty_keyboard)) }
                ThetaTextButton({
                    val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
                    if (text.length > 128 * 1024) overflow = true else if (text.isNotEmpty()) screen.paste(text)
                }, enabled = ready && !lost) { Text(strings.get(R.string.pty_paste)) }
            } else {
                Text(sessionStatus(current), modifier = Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelMedium)
            }
            ThetaTextButton({ screen.copy() }, enabled = ready && !lost) { Text(strings.get(R.string.chat_controls_copy)) }
            if (rerun != null) ThetaTextButton(rerun, enabled = !busy) { Text(strings.get(R.string.console_edit_again)) }
        }
    }
}
