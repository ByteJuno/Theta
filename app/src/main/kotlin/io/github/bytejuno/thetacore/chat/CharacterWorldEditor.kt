package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.CharacterChat
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun WorldOptions(draft: CharacterEdit, busy: Boolean) {
    val strings = uiStrings()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(strings.get(R.string.character_world_rule_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        EditorField(R.string.character_world_depth, draft.depth, busy, 1) { draft.depth = it }
        EditorField(R.string.character_world_budget, draft.budget, busy, 1) { draft.budget = it }
        SettingsSwitchRow(strings.get(R.string.character_world_recursive), draft.card.recursive,
            { draft.card = draft.card.copy(recursive = it) }, enabled = !busy)
    }
}

@Composable
internal fun WorldEditorItem(index: Int, entry: EditableLore, busy: Boolean, remove: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainerLow, shape = LocalThetaThemeTokens.current.cardShape) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.character_world_entry, index + 1), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                ThetaIconButton(onClick = remove, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_chat_delete), strings.get(R.string.character_remove))
                }
            }
            SettingsSwitchRow(strings.get(R.string.character_lore_always), entry.always, { entry.always = it }, enabled = !busy)
            if (!entry.always) EditorField(R.string.character_lore_keywords, entry.keys, busy, 1) { entry.keys = it }
            EditorField(R.string.character_lore_text, entry.text, busy) { entry.text = it }
            ThetaTextButton(onClick = { entry.advanced = !entry.advanced }) {
                Text(strings.get(if (entry.advanced) R.string.character_less else R.string.character_world_config))
            }
            if (entry.advanced) {
                EditorField(R.string.character_world_probability, entry.probability, busy, 1) { entry.probability = it }
                if (!entry.always) {
                    EditorField(R.string.character_world_secondary, entry.secondary, busy, 1) { entry.secondary = it }
                    EditorField(R.string.character_world_local_depth, entry.depth, busy, 1) { entry.depth = it }
                    SettingsSwitchRow(strings.get(R.string.character_world_case), entry.caseSensitive, { entry.caseSensitive = it }, enabled = !busy)
                    SettingsSwitchRow(strings.get(R.string.character_world_whole), entry.wholeWords, { entry.wholeWords = it }, enabled = !busy)
                }
                EditorField(R.string.character_world_priority, entry.priority, busy, 1) { entry.priority = it }
                EditorField(R.string.character_world_order, entry.order, busy, 1) { entry.order = it }
                SettingsSwitchRow(strings.get(R.string.character_world_before), entry.before, { entry.before = it }, enabled = !busy)
            }
        }
    }
}

@Composable
internal fun WorldTestSheet(story: CharacterChat, close: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val inset = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp
    var input by remember { mutableStateOf("") }
    var preview by remember(story) { mutableStateOf<LorePreview?>(null) }
    var draw by remember(story) { mutableIntStateOf(0) }
    val canRetry = remember(story) { story.card.lore.any { it.probability in 1..99 } }
    LaunchedEffect(story, input, draw) {
        preview = null
        if (input.isNotBlank()) delay(160)
        val sample = input
        preview = withContext(Dispatchers.Default) { story.world(sample.lines().takeLast(64), null) }
    }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = inset)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.character_world_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(onClick = close) { Text(strings.get(R.string.chat_close)) }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(min = 360.dp).weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                item {
                    Text(strings.get(R.string.character_world_intro), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
                }
                item {
                    ThetaTextField(input, { input = it.takeLast(16384).trimStart { c -> c.isLowSurrogate() } },
                        Modifier.fillMaxWidth(), minLines = 2, maxLines = 5, label = { Text(strings.get(R.string.character_world_query)) })
                }
                val result = preview
                if (canRetry) item {
                    ThetaTextButton(onClick = { draw++ }, enabled = result != null) {
                        Text(strings.get(R.string.character_world_retry))
                    }
                }
                if (result == null) item { ThetaLinearProgress(Modifier.fillMaxWidth()) }
                else {
                    item {
                        Text(if (result.hits.isEmpty()) strings.get(R.string.character_world_miss)
                            else strings.get(R.string.character_world_result, result.hits.count { it.included }, result.tokens, result.budget),
                            style = MaterialTheme.typography.titleSmall, color = colors.primary)
                    }
                    if (result.skippedByChance.isNotEmpty()) item {
                        Text(strings.get(R.string.character_world_skipped, result.skippedByChance.joinToString()),
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    items(result.hits, key = { it.number }) { entry ->
                        Surface(shape = LocalThetaThemeTokens.current.cardShape, color = colors.surfaceContainerHigh) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                val cause = entry.trigger ?: strings.get(R.string.character_lore_always)
                                val reason = if (entry.viaEntry) strings.get(R.string.character_world_recursive_hit, cause) else cause
                                Text(if (entry.included) strings.get(R.string.character_world_active, entry.number, reason)
                                    else strings.get(R.string.character_world_limit, entry.number), style = MaterialTheme.typography.labelLarge,
                                    color = if (entry.included) colors.primary else colors.onSurfaceVariant)
                                Text(entry.content, style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 5, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    item { Text(strings.get(R.string.character_world_test_hint), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}
