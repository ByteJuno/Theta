package io.github.bytejuno.thetacore.terminal

import android.content.ClipData
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import java.io.File
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

private sealed interface TerminalRoute {
    data object List : TerminalRoute
    data class Session(val id: String) : TerminalRoute
}

private class ManualCommand(val text: String, val folder: File, val selected: SharedFolder?, val mounts: List<SharedFolder>)

@Composable
internal fun TerminalScreen(executor: TerminalBridge, back: () -> Unit, settings: () -> Unit,
    projectDirectory: String? = null, folderStore: SharedFolders? = null, directShell: Boolean = false) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val active = LocalThetaPageActive.current
    var selected by rememberSaveable(projectDirectory, directShell) { mutableStateOf<String?>(null) }
    var openingShell by remember(executor, projectDirectory, directShell) { mutableStateOf(directShell) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var command by remember(projectDirectory) { mutableStateOf("") }
    var name by remember(projectDirectory) { mutableStateOf<String?>(null) }
    var directory by remember { mutableStateOf(false) }
    // Terminal input can include private data. Keep it in memory only while this screen is open.
    val drafts = remember(executor, projectDirectory) { mutableStateMapOf<String, String>() }
    val manualCommands = remember(executor, projectDirectory) { mutableStateMapOf<String, ManualCommand>() }
    var rerun by remember(executor, projectDirectory) { mutableStateOf<String?>(null) }
    var linux by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val folders = remember(context, folderStore) { folderStore ?: SharedFolders.local(context) }
    val config by remember(context) { WorkspaceManager.get(context) }.config.collectAsState()
    var folderView by remember(folders) { mutableStateOf<FolderSnapshot?>(null) }
    var folderIssue by remember { mutableStateOf<FolderIssue?>(null) }
    var folderSheet by remember { mutableStateOf(false) }
    var chosen by remember(projectDirectory) { mutableStateOf<SharedFolder?>(null) }
    var useProject by remember(projectDirectory) { mutableStateOf(projectDirectory != null) }
    val project = chosen?.directory ?: projectDirectory?.takeIf { useProject }?.let(::File)
    LaunchedEffect(folders, config.activeRootPath, refresh, folderSheet, active) {
        if (!active) return@LaunchedEffect
        try {
            folderView = withContext(Dispatchers.IO) { folders.snapshot() }
            if (folderIssue == FolderIssue.STORAGE) folderIssue = null
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { folderView = null; folderSheet = false; folderIssue = FolderIssue.STORAGE }
    }
    val canUseLinux = if (project == null) true else {
        val view = folderView
        view != null && (view.roots.firstOrNull()?.let { project.toPath().startsWith(it.toPath()) } == true ||
            sharedLinuxDirectory(project, view.enabled) != null)
    }
    var sessions by remember { mutableStateOf<List<TerminalSessionInfo>?>(null) }
    var output by remember(executor, selected) { mutableStateOf<ConsoleTail?>(null) }
    val session = sessions?.firstOrNull { it.sessionId == selected }
    LaunchedEffect(executor, owner, selected, refresh, active, openingShell) {
        if (!active || openingShell) return@LaunchedEffect
        val id = selected
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                try {
                    val (rows, chunk) = withContext(Dispatchers.IO) {
                        val host = executor as? HostTerminalExecutor
                        val rows = host?.consoleSessions() ?: executor.listSessions()
                        rows to id?.takeIf { value -> rows.any { it.sessionId == value } && host?.consolePty(value) == null }
                            ?.let { executor.consoleSnapshot(it) }
                    }
                    if (selected != id) break
                    val ids = rows.mapTo(mutableSetOf()) { it.sessionId }
                    drafts.keys.retainAll(ids)
                    manualCommands.keys.retainAll(ids)
                    sessions = rows
                    if (id != null && id !in ids) { rerun = null; selected = null; break }
                    output = chunk
                    delay(if (rows.any { it.sessionId == id && it.running }) 450L else 2000L)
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
        if (directShell || selected == null) back() else { selected = null; failed = false; folderIssue = null }
    }
    fun launchCommand(task: String, label: String?, mode: TerminalMode, previous: ManualCommand? = null) {
        perform {
            folderIssue = null
            val shortcut = if (previous == null) chosen else previous.selected
            val requested = previous?.folder ?: project
            val mounts = previous?.mounts ?: folderView?.enabled.orEmpty()
            val (created, pinnedCommand) = try {
                withContext(Dispatchers.IO) {
                    val request = folders.prepare(terminalExecRequest(task) { this.mode = mode }, requested, shortcut, mounts)
                    val info = executor.startSession(request, label)
                    // Pin Android storage aliases only after a successful launch.
                    val pinned = requested ?: runCatching {
                        File(info.workingDirectory).takeIf { it.isAbsolute }?.canonicalFile
                    }.getOrNull()
                    info to pinned?.let { ManualCommand(task, it, shortcut, request.mounts) }
                }
            } catch (problem: FolderException) {
                folderIssue = problem.issue
                return@perform
            }
            if (pinnedCommand != null) manualCommands[created.sessionId] = pinnedCommand
            if (previous == null) {
                name = null
                command = ""
            }
            rerun = null
            selected = created.sessionId
        }
    }
    LaunchedEffect(active, executor, projectDirectory, directShell) {
        if (!active || !openingShell) return@LaunchedEffect
        val label = strings.get(R.string.console_shell)
        selected = null
        try {
            val shell = withContext(Dispatchers.IO) {
                val request = folders.prepare(terminalExecRequest(CONSOLE_SHELL_COMMAND), projectDirectory?.let(::File), null)
                if (executor is HostTerminalExecutor) executor.openQuickShell(request, label)
                else executor.startSession(request, label)
            }
            selected = shell.sessionId
        } catch (cancel: CancellationException) { throw cancel }
        catch (problem: FolderException) { folderIssue = problem.issue }
        catch (_: Exception) { failed = true }
        openingShell = false
    }
    val hyper = LocalThetaThemeTokens.current.hyper
    ToolsPage(strings.get(R.string.console_title), ::up, actions = {
        if (!openingShell && !sessions.isNullOrEmpty()) SettingsHeaderIconAction(
            symbol = MiuixIcons.Symbol.ListView,
            fallbackDrawable = R.drawable.ic_chat_menu,
            description = strings.get(R.string.console_directory),
            enabled = !busy,
        ) { directory = true }
        if (selected?.let { (executor as? HostTerminalExecutor)?.consolePty(it) } == null) SettingsHeaderIconAction(
            symbol = MiuixIcons.Symbol.Refresh,
            fallbackDrawable = R.drawable.ic_chat_refresh,
            description = strings.get(R.string.mcp_refresh),
        ) { failed = false; refresh++ }
        SettingsHeaderIconAction(
            symbol = MiuixIcons.Symbol.Settings,
            fallbackDrawable = R.drawable.ic_theta_runtime,
            description = strings.get(R.string.host_cap_title),
        ) { settings() }
    }) {
        val sidePadding = settingsContentInset()
        if (busy || openingShell || (!failed && (sessions == null || (selected != null && session == null)))) {
            ThetaLinearProgress(Modifier.fillMaxWidth())
        }
        if (failed && rerun == null) Box(Modifier.padding(horizontal = sidePadding)) {
            SettingsHintText(strings.get(R.string.console_error))
        }
        if (rerun == null) folderIssue?.let {
            Box(Modifier.padding(horizontal = sidePadding)) {
                SettingsHintText(strings.get(it.messageId))
            }
        }
        // Avoid briefly animating the command form into view before the first session snapshot.
        if (openingShell || (directShell && selected != null && session == null && !failed)) return@ToolsPage
        var lastSession by remember { mutableStateOf<TerminalSessionInfo?>(null) }
        var lastOutput by remember { mutableStateOf<ConsoleTail?>(null) }
        SideEffect {
            if (session != null) {
                lastSession = session
                lastOutput = output
            }
        }
        val terminalRoute: TerminalRoute = if (selected != null && session != null) TerminalRoute.Session(session.sessionId) else TerminalRoute.List
        ThetaSubpageTransition(
            targetState = terminalRoute,
            depthOf = { if (it is TerminalRoute.List) 0 else 1 },
            modifier = Modifier.weight(1f),
        ) { activeRoute ->
            Column(Modifier.fillMaxSize()) {
                if (activeRoute is TerminalRoute.List) {
                    LazyColumn(Modifier.weight(1f), contentPadding = settingsPagePadding()) {
                        item {
                            SettingsCard {
                                SettingsLink(
                                    title = strings.get(R.string.shared_folders),
                                    summary = strings.get(R.string.shared_summary, chosen?.name ?: project?.path ?: strings.get(R.string.drawer_workspace),
                                        folderView?.enabled?.size ?: 0),
                                    icon = if (hyper) null else R.drawable.ic_session_groups,
                                    enabled = !busy,
                                    leadingContent = if (hyper) {
                                        {
                                            Icon(
                                                rememberSymbolPainter(MiuixIcons.Symbol.Folder),
                                                null,
                                                Modifier.size(22.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    } else null,
                                ) {
                                    folderIssue = null
                                    folderSheet = true
                                }
                                Column(Modifier.padding(horizontal = 14.dp).padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    ThetaTextField(command, { command = it.take(8192) }, Modifier.fillMaxWidth(), enabled = !busy,
                                        placeholder = { Text(strings.get(R.string.console_command)) }, maxLines = 5)
                                    if (name != null) ThetaTextField(name.orEmpty(), { name = it.take(64) },
                                        Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                                        placeholder = { Text(strings.get(R.string.console_name)) })
                                    SettingsChoiceTiles(
                                        choices = listOf(false to strings.get(R.string.console_shell), true to strings.get(R.string.console_linux)),
                                        selected = linux, enabled = !busy, available = { !it || canUseLinux },
                                    ) { linux = it }
                                    if (name == null) ThetaTextButton(onClick = { name = "" }, enabled = !busy) {
                                        Text(strings.get(R.string.console_add_name))
                                    }
                                    if (!canUseLinux && folderView != null) SettingsHintText(strings.get(R.string.project_linux_workspace))
                                    ThetaPrimaryButton(enabled = !busy && (!linux || (canUseLinux && folderView != null)), modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            val label = name?.trim()?.ifEmpty { null }
                                            launchCommand(command.ifBlank { CONSOLE_SHELL_COMMAND }, label, if (linux) TerminalMode.LINUX else TerminalMode.SHELL)
                                        }) { Text(strings.get(if (command.isBlank()) R.string.console_open else R.string.console_start)) }
                                }
                            }
                        }
                        item {
                            Box(Modifier.padding(vertical = SettingsGroupSpacing)) {
                                SettingsSectionTitle(strings.get(R.string.console_count, sessions.orEmpty().size))
                            }
                        }
                        if (sessions?.isEmpty() == true) item { SettingsHintText(strings.get(R.string.console_empty)) }
                        val rows = sessions.orEmpty()
                        itemsIndexed(rows, key = { _, row -> row.sessionId }) { index, row ->
                            TerminalSessionCard(row, false, !busy, index, rows.size) {
                                failed = false
                                selected = row.sessionId
                            }
                        }
                    }
                } else {
                    val activeId = (activeRoute as TerminalRoute.Session).id
                    val activeSession = session?.takeIf { it.sessionId == activeId }
                        ?: lastSession?.takeIf { it.sessionId == activeId }
                    if (activeSession != null) key(activeSession.sessionId) {
                        val id = activeSession.sessionId
                        val shownOutput = if (session?.sessionId == id) output else lastOutput
                        val original = manualCommands[id]?.takeUnless { activeSession.running }
                        if (original != null && rerun == id) {
                            var edited by remember { mutableStateOf(original.text) }
                            ThetaDialog(title = strings.get(R.string.console_edit_again),
                                onDismissRequest = { if (!busy) { rerun = null; failed = false; folderIssue = null } },
                                confirmLabel = strings.get(R.string.console_run_again),
                                confirmEnabled = !busy && edited.isNotBlank(),
                                onConfirm = { launchCommand(edited, activeSession.label, activeSession.mode, original) },
                                dismissLabel = strings.get(R.string.cancel), dismissEnabled = !busy) {
                                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SettingsHintText(strings.get(R.string.console_detail, strings.terminalModeLabel(activeSession.mode), original.folder.path))
                                    ThetaTextField(edited, { edited = it.take(8192) }, Modifier.fillMaxWidth(), enabled = !busy, maxLines = 6)
                                    if (failed) SettingsHintText(strings.get(R.string.console_error))
                                    folderIssue?.let { SettingsHintText(strings.get(it.messageId)) }
                                }
                            }
                        }
                        val editAgain: (() -> Unit)? = if (original == null) null else ({ failed = false; rerun = id })
                        val host = executor as? HostTerminalExecutor
                        val pty = host?.consolePty(id)
                        if (pty != null) {
                            val tabs = sessions.orEmpty().filter { host.consolePty(it.sessionId) != null }.reversed()
                            InteractiveTerminal(pty, activeSession, tabs, busy, editAgain,
                                switch = { selected = it },
                                create = { launchCommand(CONSOLE_SHELL_COMMAND, null, activeSession.mode) },
                                close = {
                                    perform {
                                        host.stopConsoleSession(id)
                                        if (selected == id) selected = tabs.lastOrNull { it.sessionId != id }?.sessionId
                                    }
                                })
                        } else SessionOutput(activeSession, shownOutput, busy, drafts[id].orEmpty(), editAgain, edit = {
                            if (it.isEmpty()) drafts.remove(id) else drafts[id] = it.take(8192)
                        }, send = { payload, newline, consumeDraft ->
                            perform {
                                withContext(Dispatchers.IO) { executor.writeSessionInput(id, payload, newline) }
                                if (consumeDraft && drafts[id] == payload) drafts.remove(id)
                            }
                        }, close = {
                            perform {
                                executor.stopSession(activeSession.sessionId)
                                if (selected == activeSession.sessionId) selected = null
                            }
                        })
                    }
                }
            }
        }
    }
    if (folderSheet) folderView?.let { snapshot ->
        SharedFolderSheet(folders, snapshot, chosen, projectDirectory, useProject, dismiss = { folderSheet = false },
            refresh = { refresh++ }, changed = { view, shortcut ->
                folderView = view
                chosen = shortcut
            }, choose = { shortcut, fromProject ->
                chosen = shortcut
                useProject = fromProject
                failed = false
                folderIssue = null
                folderSheet = false
            })
    }
    if (directory) TerminalDirectory(sessions.orEmpty(), selected, dismiss = { directory = false }) { id ->
        directory = false
        failed = false
        selected = id
    }
}

private suspend fun TerminalBridge.consoleSnapshot(id: String): ConsoleTail? {
    if (this is HostTerminalExecutor) return readConsoleTail(id)
    val chunk = readSessionOutput(id, maxChars = 65536)
    return ConsoleTail(chunk.output, chunk.truncated)
}

@Composable
private fun ColumnScope.SessionOutput(session: TerminalSessionInfo, output: ConsoleTail?, busy: Boolean,
    line: String, rerun: (() -> Unit)?, edit: (String) -> Unit, send: (String, Boolean, Boolean) -> Unit,
    close: () -> Unit) {
    val strings = uiStrings()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var frozen by remember { mutableStateOf<ConsoleTail?>(null) }
    val visible = frozen ?: output
    val text = visible?.text.orEmpty()
    val follow = frozen == null
    val latest by rememberUpdatedState(output)
    LaunchedEffect(scroll) {
        scroll.interactionSource.interactions.collect { drag ->
            if (drag is DragInteraction.Start && scroll.canScrollBackward && frozen == null) frozen = latest
        }
    }
    LaunchedEffect(follow, scroll.maxValue) {
        if (follow && scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue)
    }
    val sidePadding = settingsContentInset()
    Column(Modifier.weight(1f).imePadding().padding(start = sidePadding, end = sidePadding, top = 6.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(session.label ?: session.sessionId, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
                Text(sessionStatus(session), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            ThetaIconButton(enabled = text.isNotEmpty(), onClick = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), text))) }
            }) { Icon(painterResource(R.drawable.ic_chat_copy), strings.get(R.string.chat_controls_copy)) }
            ThetaTextButton(enabled = !busy, onClick = close) {
                Text(strings.get(if (session.running) R.string.console_stop else R.string.console_remove))
            }
        }
        Surface(Modifier.fillMaxWidth().weight(1f), shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow) {
            SelectionContainer {
                Text(text.ifEmpty { strings.get(R.string.console_silent) },
                    Modifier.verticalScroll(scroll).padding(12.dp), fontFamily = ThetaMonospace,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (!follow && output != frozen) SettingsHintText(strings.get(R.string.console_updated))
                else if (visible?.clipped == true) SettingsHintText(strings.get(R.string.console_truncated))
            }
            if (session.running || !follow || scroll.canScrollForward) {
                ThetaFilterChip(follow, { frozen = if (follow) output else null },
                    strings.get(if (follow) R.string.console_follow else R.string.console_resume), enabled = output != null,
                    leadingIcon = { Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(17.dp)) })
            }
        }
        if (rerun != null) ThetaPrimaryButton(rerun, Modifier.fillMaxWidth(), enabled = !busy) {
            Text(strings.get(R.string.console_edit_again))
        }
        if (session.running) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ConsoleKey.entries.forEach { key ->
                    val label = strings.get(key.label)
                    val description = strings.get(R.string.console_key_name, label)
                    ThetaTonalButton(
                        onClick = { send(key.sequence, false, false) },
                        enabled = !busy,
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.weight(1f).semantics { contentDescription = description },
                    ) {
                        Text(label, maxLines = 1)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                ThetaTextField(line, edit, Modifier.weight(1f), readOnly = busy, singleLine = true, monospace = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onSend = { if (!busy) send(line, true, true) }),
                    placeholder = { Text(strings.get(R.string.console_input), maxLines = 1, overflow = TextOverflow.Ellipsis) })
                ThetaIconButton(enabled = !busy, onClick = { send(line, true, true) }) {
                    Icon(painterResource(R.drawable.ic_chat_send), strings.get(R.string.chat_send))
                }
            }
        }
    }
}
