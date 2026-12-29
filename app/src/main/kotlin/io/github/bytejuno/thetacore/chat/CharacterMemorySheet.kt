package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.CharacterMemory
import io.github.bytejuno.thetacore.agent.ledger.LocalCharacter
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun CharacterMemorySheet(item: LocalCharacter, actions: CharacterLibraryActions, close: () -> Unit) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var original by retain(item.id) { mutableStateOf<CharacterMemory?>(null) }
    var draft by retain(item.id) { mutableStateOf("") }
    var enabled by retain(item.id) { mutableStateOf(false) }
    var query by remember(item.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var feedback by remember { mutableIntStateOf(0) }
    val colors = MaterialTheme.colorScheme
    suspend fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        feedback = 0
        try { action() }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { feedback = R.string.character_error }
        finally { busy = false }
    }
    LaunchedEffect(item.id) {
        if (original == null) perform {
            val saved = requireNotNull(actions.loadMemory(item.id))
            original = saved
            draft = saved.content
            enabled = saved.enabled
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(MEMORY_TYPE)) { uri ->
        if (uri != null) scope.launch {
            perform {
                val saved = requireNotNull(original)
                if (actions.loadMemory(item.id) != saved) feedback = R.string.story_memory_conflict
                else {
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri, MEMORY_MODE)).bufferedWriter().use {
                            it.write(saved.content)
                        }
                    }
                    feedback = R.string.story_memory_exported
                }
            }
        }
    }
    fun save(clear: Boolean) {
        val saved = original ?: return
        scope.launch {
            perform {
                val next = actions.saveMemory(saved, enabled && !clear, if (clear) "" else draft)
                if (next == null) feedback = R.string.story_memory_conflict else close()
            }
        }
    }
    val valid = remember(draft) { runCatching { CharacterMemory.validate(draft) }.isSuccess }
    val ready = original != null && !busy
    ThetaBottomSheet(onDismissRequest = { if (!busy) close() }, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 16.dp)) {
            Text(strings.get(R.string.story_memory_title, item.card.name), style = MaterialTheme.typography.titleLarge)
            if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsSwitchRow(strings.get(R.string.story_memory_share), enabled, { enabled = it },
                    strings.get(R.string.story_memory_hint), ready)
                ThetaTextField(draft, { draft = it }, Modifier.fillMaxWidth(), enabled = ready, minLines = 4, maxLines = 8,
                    label = { Text(strings.get(R.string.story_memory)) },
                    supportingText = { Text(strings.get(R.string.story_memory_count,
                        draft.codePointCount(0, draft.length), draft.lines().size)) })
                ThetaTextField(query, { query = it.take(200) }, Modifier.fillMaxWidth(), enabled = ready, singleLine = true,
                    label = { Text(strings.get(R.string.story_memory_search)) })
                if (query.isNotBlank()) {
                    val found = remember(draft, query) { CharacterMemory(item.id, content = draft).linesMatching(query) }
                    if (found.isEmpty()) Text(strings.get(R.string.story_memory_none))
                    found.forEach { (line, text) -> Text(strings.get(R.string.story_memory_found, line, text)) }
                }
                FlowRow {
                    ThetaTextButton(onClick = { exporter.launch(MEMORY_FILE) },
                        enabled = ready && !original?.content.isNullOrEmpty() && draft == original?.content) {
                        Text(strings.get(R.string.story_memory_export))
                    }
                    ThetaTextButton(onClick = { confirm = true }, enabled = ready && !original?.content.isNullOrEmpty()) {
                        Text(strings.get(R.string.story_memory_clear), color = colors.error)
                    }
                }
            }
            if (!valid) Text(strings.get(R.string.story_memory_invalid), color = colors.error)
            if (feedback != 0) Text(strings.get(feedback),
                color = if (feedback == R.string.story_memory_exported) colors.primary else colors.error)
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                ThetaTextButton(onClick = close, enabled = !busy) { Text(strings.get(R.string.cancel)) }
                ThetaPrimaryButton(onClick = {
                    if (draft.isBlank() && !original?.content.isNullOrBlank()) confirm = true else save(false)
                }, enabled = valid && ready) {
                    Text(strings.get(R.string.story_memory_save))
                }
            }
        }
    }
    if (confirm) ThetaDialog(
        title = strings.get(R.string.story_memory_clear), onDismissRequest = { confirm = false },
        confirmLabel = strings.get(R.string.story_memory_clear), dismissLabel = strings.get(R.string.cancel),
        destructive = true, onConfirm = { confirm = false; save(true) },
    ) { Text(strings.get(R.string.story_memory_confirm)) }
}
