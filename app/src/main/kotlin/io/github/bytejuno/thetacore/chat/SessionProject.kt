package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.PROJECT_INSTRUCTIONS_LIMIT
import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.ledger.normalizedProjectInstructions
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.workspace.projectGuideNames
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal typealias SaveProject = suspend (SessionGroup, String, String) -> Boolean

private enum class ProjectEntry { SETTINGS, GUIDES }

@Composable
internal fun ProjectWelcome(group: SessionGroup, compact: Boolean,
    files: ((SessionGroup) -> Unit)? = null, terminal: ((SessionGroup) -> Unit)? = null, save: SaveProject) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    var entry by rememberSaveable(group.id) { mutableStateOf<ProjectEntry?>(null) }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { entry = ProjectEntry.SETTINGS }
        .padding(horizontal = 10.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_session_groups), null, Modifier.size(28.dp), tint = colors.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(group.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!compact && group.workingDirectory.isNotEmpty()) {
                val folder = remember(group.workingDirectory) {
                    File(group.workingDirectory).name.ifEmpty { group.workingDirectory }
                }
                Text(folder, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis)
            }
            if (!compact && (group.instructions.isNotBlank() || group.workingDirectory.isEmpty())) {
                Text(group.instructions.ifBlank { strings.get(R.string.project_hint) },
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(painterResource(R.drawable.ic_chat_edit), strings.get(R.string.project_settings),
            Modifier.size(20.dp), tint = colors.primary)
    }
    if (!compact && group.workingDirectory.isNotEmpty()) {
        ProjectGuideShortcut(group, entry == null) { entry = ProjectEntry.GUIDES }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (files != null) ThetaSecondaryButton(onClick = { files(group) }) {
                Text(strings.get(R.string.project_files))
            }
            if (terminal != null) ThetaSecondaryButton(onClick = { terminal(group) }) {
                Text(strings.get(R.string.console_title))
            }
        }
    }
    if (entry != null) ProjectEditor(group, save, startWithGuide = entry == ProjectEntry.GUIDES) { entry = null }
}

@Composable
private fun ProjectGuideShortcut(group: SessionGroup, available: Boolean, open: () -> Unit) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = available && LocalThetaPageActive.current && lifecycle == Lifecycle.State.RESUMED
    val directory = group.workingDirectory
    var names by remember(group.id, directory) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(group.id, directory, active) {
        if (!active) return@LaunchedEffect
        names = withContext(Dispatchers.IO) {
            try { projectGuideNames(File(directory)) }
            catch (_: java.io.IOException) { emptyList() }
            catch (_: IllegalArgumentException) { emptyList() }
            catch (_: SecurityException) { emptyList() }
        }
    }
    if (names.isEmpty()) return
    val strings = uiStrings()
    val description = if (names.size == 1) strings.get(R.string.project_guide_view, names.first())
        else strings.get(R.string.project_guide_pair, names.first(), names.last())
    ThetaTonalButton(onClick = open, enabled = active) {
        Icon(painterResource(R.drawable.ic_chat_file), null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(description, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun ProjectEditor(group: SessionGroup, save: SaveProject, startWithGuide: Boolean = false, dismiss: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var original by rememberSaveable(group.id) { mutableStateOf(group.instructions) }
    var originalDirectory by rememberSaveable(group.id) { mutableStateOf(group.workingDirectory) }
    var directory by rememberSaveable(group.id) { mutableStateOf(group.workingDirectory) }
    var choosing by rememberSaveable(group.id) { mutableStateOf(false) }
    var importing by rememberSaveable(group.id) { mutableStateOf(startWithGuide) }
    var input by rememberSaveable(group.id) { mutableStateOf(group.instructions) }
    var saving by remember(group.id) { mutableStateOf(false) }
    var failed by rememberSaveable(group.id) { mutableStateOf(false) }
    var conflict by rememberSaveable(group.id) { mutableStateOf(false) }
    val stale = conflict || (!saving && (group.instructions != original || group.workingDirectory != originalDirectory))
    // If another window updates the project again, the old confirmation no longer applies.
    var reviewingReload by remember(group, input, directory) { mutableStateOf(false) }
    fun reload() {
        original = group.instructions
        originalDirectory = group.workingDirectory
        directory = originalDirectory
        input = original
        importing = false
        failed = false
        conflict = false
        reviewingReload = false
    }
    val value = remember(input) { runCatching { normalizedProjectInstructions(input) }.getOrNull() }
    val count = input.codePointCount(0, input.length)
    val invalid = value == null || count > PROJECT_INSTRUCTIONS_LIMIT
    if (choosing) {
        ProjectFolderPicker(directory, dismiss = { choosing = false }) {
            directory = it
            choosing = false
            failed = false
        }
        return
    }
    // Keep a single window while previewing files so an outgoing sheet cannot dismiss its successor.
    ThetaBottomSheet(onDismissRequest = {
        if (importing && !stale && directory.isNotEmpty()) importing = false else if (!saving) dismiss()
    }, skipPartiallyExpanded = true) {
        if (importing && !stale && directory.isNotEmpty()) {
            ProjectGuidePicker(directory, input, dismiss = { importing = false }) {
                input = it
                importing = false
                failed = false
            }
            return@ThetaBottomSheet
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            ThetaSheetHeader(strings.get(R.string.project_settings), dismiss, enabled = !saving)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(group.name, color = colors.primary, style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(strings.get(R.string.project_scope), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
                ThetaTextField(input, { input = it; failed = false }, Modifier.fillMaxWidth(),
                    label = { Text(strings.get(R.string.project_instructions)) },
                    enabled = !saving, minLines = 4, maxLines = 8, isError = invalid,
                    placeholder = { Text(strings.get(R.string.project_placeholder)) })
                Text(strings.get(R.string.project_count, count, PROJECT_INSTRUCTIONS_LIMIT), Modifier.align(Alignment.End),
                    color = if (invalid) colors.error else colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                Row(Modifier.fillMaxWidth().clickable(enabled = !saving, role = Role.Button) { choosing = true }
                    .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(painterResource(R.drawable.ic_session_groups), null, tint = colors.primary)
                    Column(Modifier.weight(1f)) {
                        Text(strings.get(R.string.project_folder), style = MaterialTheme.typography.titleMedium)
                        Text(directory.ifEmpty { strings.get(R.string.project_default) }, color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Icon(painterResource(R.drawable.ic_chat_edit), strings.get(R.string.project_choose), tint = colors.primary)
                }
                if (directory.isNotEmpty()) {
                    ThetaTextButton(onClick = { importing = true }, enabled = !saving && !stale && !invalid) {
                        Icon(painterResource(R.drawable.ic_chat_file), null)
                        Spacer(Modifier.width(8.dp))
                        Text(strings.get(R.string.project_guide_import))
                    }
                }
                if (stale || invalid || failed) Text(strings.get(when {
                    stale -> R.string.project_conflict
                    invalid -> R.string.project_invalid
                    else -> R.string.project_failed
                }), color = colors.error, style = MaterialTheme.typography.bodyMedium)
                if (stale) ThetaTextButton(onClick = {
                    if (input != original || directory != originalDirectory) reviewingReload = true else reload()
                }) { Text(strings.get(R.string.project_reload)) }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ThetaTextButton(onClick = { input = ""; failed = false }, enabled = !saving && input.isNotEmpty()) {
                    Text(strings.get(R.string.project_clear))
                }
                ThetaPrimaryButton(modifier = Modifier.weight(1f),
                    enabled = !saving && !stale && !invalid && (value != original || directory != originalDirectory),
                    onClick = {
                        if (saving || stale || invalid || value == null) return@ThetaPrimaryButton
                        saving = true
                        scope.launch {
                            try {
                                val expected = group.copy(instructions = original, workingDirectory = originalDirectory)
                                if (save(expected, value, directory)) dismiss() else conflict = true
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                saving = false
                            }
                        }
                    }) { Text(strings.get(R.string.chat_save)) }
            }
        }
    }
    if (reviewingReload && stale) ThetaDialog(
        title = strings.get(R.string.project_reload_review), onDismissRequest = { reviewingReload = false },
        confirmLabel = strings.get(R.string.project_reload_discard), destructive = true,
        dismissLabel = strings.get(R.string.project_reload_keep), onConfirm = { if (reviewingReload && !saving) reload() },
    ) {
        Text(strings.get(R.string.project_reload_warning), style = MaterialTheme.typography.bodyMedium)
        SelectionContainer {
            Column(Modifier.fillMaxWidth().heightIn(max = 210.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(strings.get(R.string.project_folder), style = MaterialTheme.typography.labelLarge)
                Text(group.workingDirectory.ifBlank { strings.get(R.string.project_default) })
                Text(strings.get(R.string.project_instructions), style = MaterialTheme.typography.labelLarge)
                Text(group.instructions.ifBlank { strings.get(R.string.project_reload_empty) })
            }
        }
    }
}
