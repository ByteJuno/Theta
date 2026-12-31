package io.github.bytejuno.thetacore.ui.plugins

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.memory.MemoryUiKeys
import io.github.bytejuno.thetacore.plugin.GitHubSkillChoice
import io.github.bytejuno.thetacore.plugin.GitHubSkillReview
import io.github.bytejuno.thetacore.plugin.ImportedSkillPreview
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.SkillSourceImporter
import io.github.bytejuno.thetacore.plugin.SkillUpdateConflict
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsCodeBlock
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SkillImportDialog(
    manager: PluginManager,
    onDismiss: () -> Unit,
    onInstalled: (String) -> Unit,
    importer: SkillSourceImporter = remember { SkillSourceImporter() },
    selection: GitHubSkillChoice? = null,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    var input by remember(selection) { mutableStateOf(selection?.label.orEmpty()) }
    var preview by remember(selection) { mutableStateOf<ImportedSkillPreview?>(null) }
    var review by remember(selection) { mutableStateOf<GitHubSkillReview?>(null) }
    var confirming by remember(selection) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun fetchPreview() {
        if (busy || input.isBlank()) return
        busy = true
        errorText = null
        preview = null
        review = null
        scope.launch {
            try {
                preview = if (selection != null) {
                    val previous = manager.previousSkill(selection)
                    val next = (previous?.selection?.state?.version ?: 0L) + 1L
                    val pinned = importer.fetchSelectedSkill(selection, next)
                    review = withContext(Dispatchers.Default) { GitHubSkillReview(selection, previous, pinned) }
                    pinned
                } else importer.fetchPreview(input) { id ->
                    manager.dataInventory.firstOrNull { it.id == id }?.state?.version
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SkillUpdateConflict) {
                preview = null
                review = null
                errorText = strings.get(R.string.skill_update_conflict)
            } catch (error: Exception) {
                errorText = strings.get(
                    R.string.skill_import_failed,
                    error.message?.takeIf { it.isNotBlank() } ?: strings.get(R.string.skill_import_unknown_error),
                )
            } finally {
                busy = false
            }
        }
    }

    fun install() {
        val current = preview ?: return
        if (busy || (review?.previous != null && !confirming)) return
        busy = true
        errorText = null
        scope.launch {
            try {
                val reviewed = review
                importer.installPreview(current, context.cacheDir) { file ->
                    if (selection == null) manager.installDataDirect(file)
                    else manager.installReviewedSkill(file, checkNotNull(reviewed))
                }
                onInstalled(current.packageName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SkillUpdateConflict) {
                preview = null
                review = null
                errorText = strings.get(R.string.skill_update_conflict)
            } catch (error: Exception) {
                errorText = strings.get(
                    R.string.skill_import_failed,
                    error.message?.takeIf { it.isNotBlank() } ?: strings.get(R.string.skill_import_unknown_error),
                )
            } finally {
                confirming = false
                busy = false
            }
        }
    }

    val update = review?.takeIf { it.previous != null }
    if (confirming && update != null) {
        ThetaDialog(
            title = strings.get(R.string.skill_update_title, update.preview.packageName),
            onDismissRequest = { if (!busy) confirming = false },
            confirmLabel = strings.get(R.string.skill_update_confirm),
            onConfirm = ::install,
            confirmEnabled = !busy,
            dismissLabel = strings.get(R.string.cancel),
            dismissEnabled = !busy,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(update.choice.label)
                SkillUpdateVersions(update)
                Text(strings.get(R.string.skill_update_warning))
                Text(update.digest, style = MaterialTheme.typography.bodySmall)
                if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
            }
        }
        return
    }

    ThetaDialog(
        title = strings.get(R.string.skill_import_title),
        onDismissRequest = { if (!busy) onDismiss() },
        confirmLabel = strings.get(when {
            update != null -> R.string.skill_update_review
            preview != null -> R.string.skill_import_install
            else -> R.string.skill_import_fetch
        }),
        onConfirm = {
            when {
                update != null -> confirming = true
                preview != null -> install()
                else -> fetchPreview()
            }
        },
        confirmEnabled = !busy && update?.unchanged != true && (preview != null || input.isNotBlank()),
        dismissLabel = strings.get(R.string.cancel),
        onDismiss = { if (!busy) onDismiss() },
        dismissEnabled = !busy,
        wide = true,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selection != null) {
                SettingsHintText(strings.get(R.string.skill_discovery_notice))
                Text(selection.label, style = MaterialTheme.typography.titleSmall)
                Text(selection.commit, style = MaterialTheme.typography.bodySmall)
            } else SettingsHintText(strings.get(R.string.skill_import_hint))
            if (selection == null) ThetaTextField(
                input,
                { input = it; preview = null; errorText = null },
                Modifier.fillMaxWidth().testTag(MemoryUiKeys.SKILL_IMPORT_INPUT),
                enabled = !busy,
                minLines = 3,
                placeholder = { Text(strings.get(R.string.skill_import_placeholder)) },
            )
            if (preview != null && selection == null) {
                ThetaSecondaryButton(
                    onClick = ::fetchPreview,
                    enabled = !busy && input.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().testTag(MemoryUiKeys.SKILL_IMPORT_FETCH),
                ) {
                    Text(strings.get(R.string.skill_import_fetch))
                }
            }
            if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
            errorText?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
            preview?.let { item ->
                SettingsCard {
                    Column(
                        Modifier.fillMaxWidth().padding(tokens.pageInset),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            strings.get(R.string.skill_import_preview_header, item.skills.size, item.sourceLabel),
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.primary,
                        )
                        Text(
                            strings.get(R.string.skill_import_plugin_id, item.pluginId, item.versionCode),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    review?.let {
                        SettingsHintText(strings.get(R.string.skill_update_unverified, it.digest))
                    }
                    if (update != null) SkillUpdateChanges(update)
                    if (update == null) {
                        item.reviewMarkdown?.let { text ->
                            SkillDocumentPreview(strings.get(R.string.skill_discovery_main_document), text, initiallyExpanded = true)
                        }
                        item.reviewDocuments.forEach { (path, text) -> SkillDocumentPreview(path, text) }
                    }
                    item.skills.forEach { skill ->
                        SettingsCardDivider()
                        Column(
                            Modifier.fillMaxWidth().padding(tokens.pageInset),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(skill.name, style = MaterialTheme.typography.bodyLarge)
                            if (skill.description.isNotBlank()) {
                                Text(skill.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SkillDocumentPreview(path: String, text: String, initiallyExpanded: Boolean = false) {
    var expanded by remember(path, text) { mutableStateOf(initiallyExpanded) }
    SettingsCardDivider()
    val tokens = LocalThetaThemeTokens.current
    Column(Modifier.padding(horizontal = tokens.pageInset)) {
        PluginDisclosureRow(
            title = uiStrings().get(if (expanded) R.string.skill_discovery_hide_document else R.string.skill_discovery_show_document, path),
            icon = R.drawable.ic_chat_file,
            expanded = expanded,
            onClick = { expanded = !expanded },
        )
        ThetaExpandable(expanded) { SettingsCodeBlock(text) }
    }
}

@Composable
private fun SkillUpdateVersions(review: GitHubSkillReview) {
    val previous = checkNotNull(review.previous).selection.state
    Text(uiStrings().get(R.string.skill_update_versions,
        previous.version, checkNotNull(previous.githubSkill).commit, review.preview.versionCode, review.choice.commit),
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun SkillUpdateChanges(review: GitHubSkillReview) {
    val strings = uiStrings()
    val before = checkNotNull(review.previous).documents
    Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SkillUpdateVersions(review)
        if (review.unchanged) SettingsHintText(strings.get(R.string.skill_update_identical))
        review.changes.forEach { path ->
            val kind = when (path) {
                !in before -> R.string.skill_update_added
                !in review.documents -> R.string.skill_update_removed
                else -> R.string.skill_update_changed
            }
            Text(strings.get(kind, path), style = MaterialTheme.typography.titleSmall)
            before[path]?.let { SkillDocumentPreview(strings.get(R.string.skill_update_before, path), it) }
            review.documents[path]?.let { SkillDocumentPreview(strings.get(R.string.skill_update_after, path), it) }
        }
        review.documents.filterKeys { it !in review.changes }.forEach { (path, text) -> SkillDocumentPreview(path, text) }
    }
}
