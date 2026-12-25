package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.workspace.*
import java.io.File
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal fun ProjectFolderPicker(initial: String, dismiss: () -> Unit, roots: List<File>? = null, choose: (String) -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val manager = remember(context) { WorkspaceManager.get(context) }
    val scope = rememberCoroutineScope()
    var path by rememberSaveable { mutableStateOf(initial) }
    var query by rememberSaveable(path) { mutableStateOf("") }
    var creating by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var directory by remember(path, roots) { mutableStateOf<File?>(null) }
    var entries by remember(path, roots) { mutableStateOf<List<BrowserEntry>?>(null) }
    fun accessible(target: File) = roots == null || isFolderPickerLocation(roots, target)
    LaunchedEffect(path, roots) {
        error = false
        try {
            val (folder, children) = withContext(Dispatchers.IO) {
                val target = if (path.isNotEmpty()) File(path) else {
                    val root = roots?.firstOrNull()
                    if (root == null || root == manager.config.value.activeRootDir.canonicalFile) manager.rootDir.canonicalFile else root
                }
                val root = requireProjectDirectory(target)
                require(accessible(root))
                root to WorkspaceBrowser(root, project = true).entries("").filter { it.folder && accessible(File(root, it.name)) }
            }
            directory = folder
            entries = children
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { error = true }
    }
    val current = directory
    if (creating || editing) {
        var input by rememberSaveable(creating) { mutableStateOf(if (creating) "" else current?.path ?: path) }
        var failed by remember { mutableStateOf(false) }
        fun close() { if (!busy) { creating = false; editing = false } }
        ThetaDialog(title = strings.get(if (creating) R.string.files_create else R.string.project_path),
            onDismissRequest = ::close, dismissLabel = strings.get(R.string.cancel), onDismiss = ::close,
            confirmLabel = strings.get(if (creating) R.string.files_create_done else R.string.project_go),
            confirmEnabled = !busy && input.isNotBlank(), onConfirm = {
                if (busy) return@ThetaDialog
                busy = true
                val name = input.trim()
                scope.launch {
                    try {
                        path = withContext(Dispatchers.IO) {
                            if (creating) {
                                val parent = requireNotNull(current)
                                WorkspaceBrowser(parent, project = true).createFolder("", name)
                                File(parent, name).path
                            } else {
                                val target = File(name)
                                require(target.isAbsolute)
                                requireProjectDirectory(target.canonicalFile).also { require(accessible(it)) }.path
                            }
                        }
                        creating = false
                        editing = false
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { failed = true }
                    finally { busy = false }
                }
            }) {
            ThetaTextField(input, { input = it; failed = false }, Modifier.fillMaxWidth(),
                singleLine = true, enabled = !busy, isError = failed,
                label = { Text(strings.get(if (creating) R.string.files_name else R.string.project_path)) })
            if (failed) Text(strings.get(R.string.files_error), color = colors.error)
        }
        return
    }
    val shown = remember(entries, query) { entries.orEmpty().filter { it.name.contains(query.trim(), ignoreCase = true) } }
    val inset = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = inset),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.project_choose), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(onClick = dismiss) { Text(strings.get(R.string.cancel)) }
            }
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { editing = true }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(current?.path ?: path.ifEmpty { strings.get(R.string.files_root) }, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                Icon(painterResource(R.drawable.ic_chat_edit), strings.get(R.string.project_path), tint = colors.primary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ThetaTextButton(onClick = { path = "" }, enabled = path.isNotEmpty()) { Text(strings.get(R.string.drawer_workspace)) }
                roots.orEmpty().drop(1).forEachIndexed { index, volume ->
                    ThetaTextButton(onClick = { path = volume.path }, enabled = current != volume) {
                        Text(if (index == 0) strings.get(R.string.shared_storage) else volume.name)
                    }
                }
                ThetaTextButton(onClick = { current?.parent?.let { path = it } }, enabled = current?.parentFile?.let(::accessible) == true) {
                    Text(strings.get(R.string.files_up))
                }
                ThetaTextButton(onClick = { creating = true }, enabled = current != null) { Text(strings.get(R.string.files_create)) }
            }
            if (entries.orEmpty().size > 5) ThetaSearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = strings.get(R.string.project_folder_search),
                modifier = Modifier.fillMaxWidth(),
            )
            key(path, query) {
                LazyColumn(Modifier.weight(1f, fill = false).heightIn(min = 96.dp, max = 330.dp)) {
                    if (error) item { Text(strings.get(R.string.project_folder_error), color = colors.error) }
                    else if (entries == null) item { ThetaLinearProgress(Modifier.fillMaxWidth()) }
                    else if (shown.isEmpty()) item {
                        Text(strings.get(if (query.isEmpty()) R.string.project_no_folders else R.string.files_no_match),
                            Modifier.padding(vertical = 12.dp), color = colors.onSurfaceVariant)
                    }
                    items(shown, key = { it.path }) { entry ->
                        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) {
                            if (current != null) path = File(current, entry.name).path
                        }.heightIn(min = 50.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (LocalThetaThemeTokens.current.hyper) {
                                Icon(rememberSymbolPainter(MiuixIcons.Symbol.Folder), null, Modifier.size(20.dp), tint = colors.primary)
                            } else {
                                Icon(painterResource(R.drawable.ic_session_groups), null, tint = colors.primary)
                            }
                            Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (initial.isNotEmpty()) ThetaTextButton(onClick = { choose("") }) { Text(strings.get(R.string.project_follow)) }
                ThetaPrimaryButton(onClick = { if (current != null) choose(current.path) },
                    modifier = Modifier.weight(1f), enabled = current != null && current !in roots.orEmpty()) { Text(strings.get(R.string.project_use)) }
            }
        }
    }
}
