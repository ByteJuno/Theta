package io.github.bytejuno.thetacore.workspace

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal fun WorkspaceScreen(manager: WorkspaceManager, back: () -> Unit, settings: () -> Unit, terminal: () -> Unit,
    projectDirectory: String? = null) {
    val config by manager.config.collectAsState()
    key(projectDirectory, config.activeRootPath) {
        val browser = remember {
            if (projectDirectory == null) WorkspaceBrowser(config.activeRootDir)
            else WorkspaceBrowser(java.io.File(projectDirectory), project = true)
        }
        var showChanges by rememberSaveable { mutableStateOf(false) }
        WorkspaceFiles(browser, back, settings, terminal, projectDirectory) { showChanges = true }
        if (showChanges) WorkspaceChangesSheet(manager.operations.changes, projectDirectory ?: config.activeRootPath) {
            showChanges = false
        }
    }
}

@Composable
private fun WorkspaceFiles(browser: WorkspaceBrowser, back: () -> Unit, settings: () -> Unit, terminal: () -> Unit,
    projectDirectory: String?, changes: () -> Unit) {
    val strings = uiStrings()
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var path by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable(path) { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var failed by remember(path, revision) { mutableStateOf(false) }
    var entries by remember(path, revision) { mutableStateOf<List<BrowserEntry>?>(null) }
    LaunchedEffect(path, revision) {
        try { entries = withContext(Dispatchers.IO) { browser.entries(path) } }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    fun perform(message: Int, operation: suspend () -> String) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { operation() }
                query = ""
                revision++
                notice = strings.get(message, result)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { notice = strings.get(R.string.files_error) }
            finally { busy = false }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val folder = path
        if (uri != null) perform(R.string.files_imported) { browser.importDocument(folder, resolver, uri) }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(WORKSPACE_EXPORT_MIME)) { uri ->
        val file = exporting
        exporting = null
        if (uri != null && file != null) perform(R.string.files_exported) {
            browser.exportDocument(file, resolver, uri)
            file.substringAfterLast('/')
        }
    }
    fun up() {
        notice = null
        if (path.isEmpty()) back() else path = path.substringBeforeLast('/', "")
    }
    val shown = remember(entries, query) { entries.orEmpty().filter { it.name.contains(query.trim(), true) } }
    val hyper = LocalThetaThemeTokens.current.hyper
    ToolsPage(strings.get(if (projectDirectory == null) R.string.drawer_workspace else R.string.project_files), ::up, actions = {
        SettingsHeaderIconAction(
            symbol = MiuixIcons.Symbol.Refresh,
            fallbackDrawable = R.drawable.ic_chat_refresh,
            description = strings.get(R.string.mcp_refresh),
            enabled = !busy,
        ) { revision++; notice = null }
        SettingsHeaderIconAction(
            symbol = MiuixIcons.Symbol.Settings,
            fallbackDrawable = R.drawable.ic_theta_runtime,
            description = strings.get(R.string.host_cap_title),
            enabled = !busy,
        ) { settings() }
    }) {
        val context = LocalContext.current
        val sidePadding = settingsContentInset()
        Column(Modifier.fillMaxWidth().padding(horizontal = sidePadding)) {
            ThetaSearchField(query, { query = it.take(128) }, strings.get(R.string.files_search))
            if (busy || (entries == null && !failed)) ThetaLinearProgress(Modifier.fillMaxWidth())
        }
        key(path, query) {
            LazyColumn(Modifier.weight(1f),
                contentPadding = PaddingValues(start = sidePadding, end = sidePadding, top = 8.dp, bottom = 24.dp)) {
                item {
                    FlowRow(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThetaPrimaryButton(enabled = !busy, onClick = { importer.launch(arrayOf(WORKSPACE_MIME)) }) {
                            Text(strings.get(R.string.files_import))
                        }
                        ThetaSecondaryButton(enabled = !busy, onClick = { creating = true }) { Text(strings.get(R.string.files_create)) }
                        ThetaTextButton(enabled = !busy, onClick = terminal) { Text(strings.get(R.string.console_title)) }
                        ThetaTextButton(enabled = !busy, onClick = changes) { Text(strings.get(R.string.workspace_changes)) }
                    }
                }
                notice?.let { message -> item { SettingsHintText(message) } }
                item {
                    Column(Modifier.padding(bottom = 8.dp)) {
                        SettingsSectionTitle(path.ifEmpty { projectDirectory ?: strings.get(R.string.files_root) })
                    }
                }
                if (path.isNotEmpty()) item {
                    SettingsCard(Modifier.padding(bottom = 12.dp)) {
                        SettingsLink(strings.get(R.string.files_up), null, R.drawable.ic_settings_back, !busy, onClick = ::up)
                    }
                }
                if (failed) item {
                    SettingsEmptyStateCard(R.drawable.ic_chat_file, strings.get(R.string.files_unavailable),
                        strings.get(R.string.files_error), strings.get(R.string.mcp_refresh)) { revision++ }
                } else if (entries != null && shown.isEmpty()) item {
                    if (query.isBlank()) {
                        SettingsEmptyStateCard(R.drawable.ic_session_groups, strings.get(R.string.files_empty))
                    } else {
                        SettingsEmptyStateCard(R.drawable.ic_chat_search, strings.get(R.string.files_no_match),
                            query, strings.get(R.string.chat_search_clear)) { query = String() }
                    }
                }
                itemsIndexed(shown, key = { _, entry -> entry.path }) { index, entry ->
                    SettingsListItem(index, shown.size) {
                        SettingsLink(
                            title = entry.name,
                            summary = if (entry.folder) null else Formatter.formatShortFileSize(context, entry.size),
                            icon = when {
                                entry.folder && hyper -> null
                                entry.folder -> R.drawable.ic_session_groups
                                else -> R.drawable.ic_chat_file
                            },
                            enabled = !busy,
                            leadingContent = if (entry.folder && hyper) {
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
                            if (entry.folder) { notice = null; path = entry.path } else selected = entry.path
                        }
                    }
                }
            }
        }
    }
    if (creating) {
        var name by rememberSaveable { mutableStateOf("") }
        ThetaDialog(title = strings.get(R.string.files_create), onDismissRequest = { creating = false },
            confirmLabel = strings.get(R.string.files_create_done), confirmEnabled = name.isNotBlank(),
            dismissLabel = strings.get(R.string.cancel), onConfirm = {
                creating = false
                val folder = path
                perform(R.string.files_created) { browser.createFolder(folder, name); name.trim() }
            }) {
            ThetaTextField(name, { name = it.take(120) }, Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text(strings.get(R.string.files_name)) })
        }
    }
    selected?.let { file ->
        val name = file.substringAfterLast('/')
        var preview by remember(file) { mutableStateOf<FilePreview?>(null) }
        var unavailable by remember(file) { mutableStateOf(false) }
        LaunchedEffect(file) {
            try { preview = withContext(Dispatchers.IO) { browser.preview(file) } }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { unavailable = true }
        }
        ThetaDialog(title = name, onDismissRequest = { selected = null },
            confirmLabel = strings.get(R.string.files_export), confirmEnabled = preview != null,
            dismissLabel = strings.get(R.string.close), onConfirm = {
                exporting = file
                selected = null
                exporter.launch(name)
            }) {
            val value = preview
            when {
                unavailable -> Text(strings.get(R.string.files_error))
                value == null -> ThetaLinearProgress(Modifier.fillMaxWidth())
                value.text == null -> Text(strings.get(R.string.files_binary))
                value.text.isEmpty() -> Text(strings.get(R.string.files_blank))
                else -> {
                    if (value.truncated) SettingsHintText(strings.get(R.string.files_partial))
                    SelectionContainer { Text(value.text, Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                        fontFamily = ThetaMonospace, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}
