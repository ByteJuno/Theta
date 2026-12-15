package io.github.bytejuno.thetacore.terminal

import android.content.ClipData
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import java.io.File
import kotlinx.coroutines.*

@Composable
internal fun TerminalScreen(executor: TerminalBridge, back: () -> Unit, settings: () -> Unit,
    projectDirectory: String? = null) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val active = LocalThetaPageActive.current
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var command by remember { mutableStateOf("") }
    var linux by rememberSaveable { mutableStateOf(false) }
    val project = remember(projectDirectory) { projectDirectory?.let(::File) }
    val canUseLinux = if (project == null) true else {
        val context = LocalContext.current
        val config by remember(context) { WorkspaceManager.get(context) }.config.collectAsState()
        val mapped by produceState(false, project, config.activeRootPath) {
            value = withContext(Dispatchers.IO) {
                runCatching { project.toPath().startsWith(config.activeRootDir.canonicalFile.toPath()) }.getOrDefault(false)
            }
        }
        mapped
    }
    var sessions by remember { mutableStateOf<List<TerminalSessionInfo>?>(null) }
    var output by remember(selected) { mutableStateOf<TerminalOutputChunk?>(null) }
    val session = sessions?.firstOrNull { it.sessionId == selected }
    LaunchedEffect(executor, owner, selected, refresh, active) {
        if (!active) return@LaunchedEffect
        val id = selected
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                try {
                    val (rows, chunk) = withContext(Dispatchers.IO) {
                        val rows = executor.listSessions()
                        rows to id?.takeIf { value -> rows.any { it.sessionId == value } }
                            ?.let { executor.readSessionOutput(it, maxChars = 65536) }
                    }
                    if (selected != id) break
                    sessions = rows
                    if (id != null && chunk == null) { selected = null; break }
                    if (chunk?.output != output?.output || chunk?.running != output?.running ||
                        chunk?.truncated != output?.truncated) output = chunk
                    delay(if (chunk?.running == true) 450L else 2000L)
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { failed = true; break }
            }
        }
    }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try { action() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { failed = true }
            finally { busy = false; refresh++ }
        }
    }
    fun up() {
        if (selected == null) back() else { selected = null; failed = false }
    }
    ToolsPage(strings.get(R.string.console_title), ::up, actions = {
        IconButton(onClick = { failed = false; refresh++ }) {
            Icon(painterResource(R.drawable.ic_chat_refresh), strings.get(R.string.mcp_refresh))
        }
        IconButton(onClick = settings) {
            Icon(painterResource(R.drawable.ic_settings_workspace), strings.get(R.string.host_cap_title))
        }
    }) {
        if (busy || (sessions == null && !failed)) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (failed) SettingsHintText(strings.get(R.string.console_error))
        if (selected == null) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    SettingsCard {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (projectDirectory != null) SettingsHintText(projectDirectory)
                            ThetaTextField(command, { command = it.take(8192) }, Modifier.fillMaxWidth(), enabled = !busy,
                                placeholder = { Text(strings.get(R.string.console_command)) }, maxLines = 5)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FilterChip(!linux, { linux = false }, { Text(strings.get(R.string.console_shell)) }, enabled = !busy)
                                FilterChip(linux, { linux = true }, { Text(strings.get(R.string.console_linux)) }, enabled = !busy && canUseLinux)
                            }
                            if (!canUseLinux) SettingsHintText(strings.get(R.string.project_linux_workspace))
                            ThetaPrimaryButton(enabled = !busy && command.isNotBlank() && (!linux || canUseLinux), modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    val task = command
                                    val mode = if (linux) TerminalMode.LINUX else TerminalMode.SHELL
                                    perform {
                                        val created = withContext(Dispatchers.IO) {
                                            executor.startSession(terminalExecRequest(task) { this.mode = mode }.inProject(project))
                                        }
                                        selected = created.sessionId
                                        command = ""
                                    }
                                }) { Text(strings.get(R.string.console_start)) }
                        }
                    }
                }
                item { SettingsSectionTitle(strings.get(R.string.console_sessions)) }
                if (sessions?.isEmpty() == true) item { SettingsHintText(strings.get(R.string.console_empty)) }
                items(sessions.orEmpty(), key = { it.sessionId }) { row ->
                    SettingsCard {
                        SettingsLink(row.label ?: row.sessionId, sessionStatus(row), R.drawable.ic_chat_task, !busy) {
                            failed = false
                            selected = row.sessionId
                        }
                    }
                }
            }
        } else if (session != null) key(session.sessionId) {
            SessionOutput(session, output, busy, send = { line, onSent ->
                perform { executor.writeSessionInput(session.sessionId, line, true); onSent() }
            }, close = {
                perform {
                    executor.stopSession(session.sessionId)
                    if (selected == session.sessionId) selected = null
                }
            })
        }
    }
}

@Composable
private fun sessionStatus(session: TerminalSessionInfo): String {
    val strings = uiStrings()
    return if (session.running) strings.get(R.string.console_running, session.mode.name)
    else strings.get(R.string.console_finished, session.mode.name, session.exitCode?.toString().orEmpty())
}

@Composable
private fun ColumnScope.SessionOutput(session: TerminalSessionInfo, output: TerminalOutputChunk?, busy: Boolean,
    send: (String, () -> Unit) -> Unit, close: () -> Unit) {
    val strings = uiStrings()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var line by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    val text = output?.output.orEmpty()
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.isScrollInProgress to scroll.canScrollForward }.collect { (moving, more) ->
            if (moving) follow = !more
        }
    }
    LaunchedEffect(scroll.maxValue) { if (follow && !scroll.isScrollInProgress) scroll.scrollTo(scroll.maxValue) }
    Column(Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(session.label ?: session.sessionId, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                Text(sessionStatus(session), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            IconButton(enabled = text.isNotEmpty(), onClick = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), text))) }
            }) { Icon(painterResource(R.drawable.ic_chat_copy), strings.get(R.string.chat_controls_copy)) }
            TextButton(enabled = !busy, onClick = close) {
                Text(strings.get(if (session.running) R.string.console_stop else R.string.console_remove))
            }
        }
        Surface(Modifier.fillMaxWidth().weight(1f), shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow) {
            SelectionContainer {
                Text(text.ifEmpty { strings.get(R.string.console_silent) },
                    Modifier.verticalScroll(scroll).padding(12.dp), fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (output?.truncated == true) SettingsHintText(strings.get(R.string.console_truncated))
        if (session.running) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ThetaTextField(line, { line = it.take(8192) }, Modifier.weight(1f), enabled = !busy,
                    singleLine = true, placeholder = { Text(strings.get(R.string.console_input)) })
                IconButton(enabled = !busy, onClick = { send(line) { line = "" } }) {
                    Icon(painterResource(R.drawable.ic_chat_send), strings.get(R.string.chat_send))
                }
            }
        }
    }
}
