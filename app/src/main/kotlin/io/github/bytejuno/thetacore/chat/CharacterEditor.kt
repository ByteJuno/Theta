package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.settings.LocalSettingsSidePadding
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.ToolsPage
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun String.terms() = split(',', '，').map(String::trim).filter(String::isNotEmpty).distinct()

internal class EditableLore(private val initial: CharacterLore) {
    var keys by mutableStateOf(initial.keys.joinToString())
    var text by mutableStateOf(initial.text)
    var always by mutableStateOf(initial.always)
    var secondary by mutableStateOf(initial.secondary.joinToString())
    var caseSensitive by mutableStateOf(initial.caseSensitive)
    var wholeWords by mutableStateOf(initial.wholeWords)
    var before by mutableStateOf(initial.before)
    var depth by mutableStateOf(initial.depth?.toString().orEmpty())
    var priority by mutableStateOf(initial.priority.toString())
    var order by mutableStateOf(initial.order.toString())
    var probability by mutableStateOf(initial.probability.toString())
    var advanced by mutableStateOf(false)
    fun valid() = (depth.isBlank() || depth.toIntOrNull() in 0..64) && priority.toIntOrNull() != null &&
        order.toIntOrNull() != null && probability.toIntOrNull() in 0..100
    fun build() = initial.copy(keys = if (keys == initial.keys.joinToString()) initial.keys else keys.terms(),
        secondary = if (secondary == initial.secondary.joinToString()) initial.secondary else secondary.terms(),
        text = text, always = always, depth = depth.toIntOrNull(), priority = priority.toIntOrNull() ?: 0,
        order = order.toIntOrNull() ?: 0, caseSensitive = caseSensitive, wholeWords = wholeWords, before = before,
        probability = probability.toIntOrNull() ?: 100)
}

/** Retained through configuration changes without putting an image or the original JSON into saved state. */
internal class CharacterEdit(val expected: LocalCharacter? = null, val imported: ImportedCharacter? = null) {
    private val original = expected?.card ?: imported?.card ?: CharacterCard("")
    private val initialFavorite = expected?.favorite ?: imported?.favorite ?: false
    var card by mutableStateOf(original)
    var favorite by mutableStateOf(initialFavorite)
    var image by mutableStateOf(imported?.image)
    var tags by mutableStateOf(original.tags.joinToString())
    var depth by mutableStateOf(original.loreDepth.toString())
    var budget by mutableStateOf(original.loreBudget?.toString().orEmpty())
    val greetings = original.alternatives.toMutableStateList()
    val lore = original.lore.map(::EditableLore).toMutableStateList()
    fun validNumbers() = depth.toIntOrNull() in 0..64 && (budget.isBlank() || (budget.toIntOrNull() ?: -1) >= 0) && lore.all { it.valid() }
    fun build() = card.copy(name = card.name.trim(), alternatives = greetings.toList(),
        loreDepth = depth.toIntOrNull() ?: 6, loreBudget = budget.toIntOrNull(),
        tags = if (tags == original.tags.joinToString()) original.tags else tags.terms(), lore = lore.map { it.build() })
    fun dirty() = card != original || favorite != initialFavorite || image !== imported?.image || !validNumbers() || build() != original
}

@Composable
internal fun CharacterEditor(draft: CharacterEdit, actions: CharacterLibraryActions, back: () -> Unit,
    saved: (LocalCharacter) -> Unit) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val scroll = rememberLazyListState()
    var advanced by rememberSaveable { mutableStateOf(false) }
    var world by rememberSaveable { mutableStateOf(false) }
    var testing by remember { mutableStateOf<CharacterChat?>(null) }
    val numbersValid by remember(draft) { derivedStateOf { draft.validNumbers() } }
    var discard by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    val expected = draft.expected
    val card = draft.card
    val current by produceState<ByteArray?>(null, expected?.id) {
        if (expected?.hasPortrait == true) value = try { actions.portrait(expected.id) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    draft.image = withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openInputStream(uri)).use { characterPortrait(it.readNBytes(32 * 1024 * 1024 + 1)) }
                    }
                    error = 0
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = R.string.character_portrait_failed }
                finally { busy = false }
            }
        }
    }
    fun save(copy: Boolean) {
        if (busy) return
        busy = true
        val value = draft.build()
        scope.launch {
            try {
                val image = draft.image ?: if (copy && expected?.hasPortrait == true) requireNotNull(current) else null
                val result = actions.save(if (copy) null else expected, value.checked(), draft.favorite, image)
                if (result == null) error = R.string.character_changed else saved(result)
            } catch (e: CancellationException) { throw e }
            catch (_: IllegalArgumentException) { error = R.string.character_invalid }
            catch (_: Exception) { error = R.string.character_error }
            finally { busy = false }
        }
    }
    val title = when {
        expected != null -> R.string.character_edit
        draft.imported != null -> R.string.character_preview
        else -> R.string.character_create
    }
    ToolsPage(strings.get(title), back = { if (!busy) { if (draft.dirty()) discard = true else back() } }, actions = {
        ThetaIconButton(onClick = { draft.favorite = !draft.favorite }, enabled = !busy) {
            Icon(painterResource(R.drawable.ic_character_heart),
                strings.get(if (draft.favorite) R.string.character_unfavorite else R.string.character_favorite),
                tint = if (draft.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
        }
    }) {
        val sidePadding = LocalSettingsSidePadding.current
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(start = sidePadding + 16.dp, end = sidePadding + 16.dp, top = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    CharacterAvatar(card.name, draft.image ?: current, Modifier.size(72.dp))
                    ThetaSecondaryButton(onClick = { pick.launch(CharacterFiles.portraitTypes) }, enabled = !busy) {
                        Text(strings.get(R.string.character_portrait))
                    }
                }
            }
            item {
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        EditorField(R.string.character_name, card.name, busy, 1) { draft.card = draft.card.copy(name = it) }
                        EditorField(R.string.character_description, card.description, busy, 3) { draft.card = draft.card.copy(description = it) }
                        EditorField(R.string.character_personality, card.personality, busy) { draft.card = draft.card.copy(personality = it) }
                        EditorField(R.string.character_scenario, card.scenario, busy) { draft.card = draft.card.copy(scenario = it) }
                        EditorField(R.string.character_greeting, card.greeting, busy, 3) { draft.card = draft.card.copy(greeting = it) }
                        Text(strings.get(R.string.character_markers), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                ThetaSecondaryButton(onClick = { advanced = !advanced }, modifier = Modifier.fillMaxWidth()) {
                    Text(strings.get(if (advanced) R.string.character_less else R.string.character_advanced))
                }
            }
            if (advanced) {
                item {
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            EditorField(R.string.character_tags, draft.tags, busy, 1) { draft.tags = it }
                            EditorField(R.string.character_author, card.author, busy, 1) { draft.card = draft.card.copy(author = it) }
                            EditorField(R.string.character_example, card.examples, busy) { draft.card = draft.card.copy(examples = it) }
                            EditorField(R.string.character_instructions, card.instructions, busy) { draft.card = draft.card.copy(instructions = it) }
                        }
                    }
                }
                itemsIndexed(draft.greetings) { index, value ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            EditorField(R.string.character_alternatives, value, busy) { draft.greetings[index] = it }
                        }
                        ThetaIconButton(onClick = { draft.greetings.removeAt(index) }, enabled = !busy) {
                            if (LocalThetaThemeTokens.current.hyper) {
                                Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1), strings.get(R.string.character_remove), Modifier.size(18.dp))
                            } else {
                                Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.character_remove))
                            }
                        }
                    }
                }
                item {
                    ThetaTextButton(onClick = { draft.greetings.add("") }, enabled = !busy && draft.greetings.size < 32) {
                        Text(strings.get(R.string.character_add_greeting))
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThetaSecondaryButton(onClick = { world = !world }, modifier = Modifier.weight(1f)) {
                        Text(strings.get(R.string.character_lore_count, draft.lore.size))
                    }
                    if (draft.lore.isNotEmpty()) ThetaTextButton(onClick = {
                        val snapshot = draft.build()
                        if (runCatching { snapshot.checked() }.isFailure) error = R.string.character_invalid
                        else { error = 0; testing = CharacterChat(expected?.id.orEmpty(), snapshot) }
                    }, enabled = numbersValid && !busy) { Text(strings.get(R.string.character_world_test)) }
                }
            }
            if (world) {
                item { WorldOptions(draft, busy) }
                itemsIndexed(draft.lore) { index, entry ->
                    WorldEditorItem(index, entry, busy) { draft.lore.remove(entry) }
                }
                item {
                    ThetaTextButton(onClick = { draft.lore.add(EditableLore(CharacterLore(emptyList(), ""))) },
                        enabled = !busy && draft.lore.size < 256) { Text(strings.get(R.string.character_lore_add)) }
                }
            }
        }
        if (!numbersValid || error != 0) Text(strings.get(if (numbersValid) error else R.string.character_world_numbers), Modifier.padding(horizontal = sidePadding + 16.dp),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        val copy = error == R.string.character_changed
        ThetaPrimaryButton(modifier = Modifier.fillMaxWidth().padding(horizontal = sidePadding + 16.dp, vertical = 8.dp),
            enabled = numbersValid && !busy && card.name.isNotBlank(), onClick = { save(copy) }) {
            Text(strings.get(if (copy) R.string.character_copy else R.string.chat_save))
        }
    }
    testing?.let { WorldTestSheet(it) { testing = null } }
    if (discard) ThetaDialog(title = strings.get(R.string.character_check_changes), onDismissRequest = { discard = false },
        confirmLabel = strings.get(R.string.character_discard), dismissLabel = strings.get(R.string.character_keep),
        destructive = true, onConfirm = back) { Text(strings.get(R.string.character_unsaved)) }
}

@Composable
internal fun EditorField(label: Int, value: String, busy: Boolean, lines: Int = 2, change: (String) -> Unit) {
    val strings = uiStrings()
    ThetaTextField(value, change, Modifier.fillMaxWidth(), enabled = !busy, label = { Text(strings.get(label)) },
        singleLine = lines == 1, minLines = lines, maxLines = if (lines == 1) 1 else 7)
}
