package io.github.bytejuno.thetacore.chat

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.CharacterCard
import io.github.bytejuno.thetacore.agent.ledger.LocalCharacter
import io.github.bytejuno.thetacore.settings.AddAction
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import io.github.bytejuno.thetacore.settings.SettingsHeaderIconAction
import io.github.bytejuno.thetacore.settings.ToolsPage
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class CharacterLibraryActions(
    val list: suspend () -> List<LocalCharacter>,
    val portrait: suspend (String) -> ByteArray?,
    val save: suspend (LocalCharacter?, CharacterCard, Boolean, ByteArray?) -> LocalCharacter?,
    val delete: suspend (LocalCharacter) -> Boolean,
    val start: suspend (LocalCharacter, String, String, String) -> Unit,
) {
    constructor(owner: ChatSessionOwner) : this(owner::characterLibrary, owner::characterPortrait,
        owner::saveCharacter, owner::deleteCharacter, owner::startCharacter)
}

internal fun List<LocalCharacter>.matchingCharacters(query: String, favorites: Boolean): List<LocalCharacter> {
    val parts = query.trim().split(CharacterFiles.wordBoundary).filter(String::isNotEmpty).distinct()
    return filter { item ->
        val card = item.card
        (!favorites || item.favorite) && parts.all { term ->
            card.name.contains(term, true) || card.author.contains(term, true) || card.tags.any { it.contains(term, true) } ||
                card.description.contains(term, true) || card.scenario.contains(term, true) || card.personality.contains(term, true)
        }
    }
}

@Composable
internal fun CharacterLibraryScreen(actions: CharacterLibraryActions, back: () -> Unit, onCharacterStarted: () -> Unit, onPersonas: () -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val grid = rememberLazyGridState()
    var query by rememberSaveable { mutableStateOf("") }
    var favorites by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<LocalCharacter?>(null) }
    var editing by retain { mutableStateOf<CharacterEdit?>(null) }
    var exporting by retain { mutableStateOf<LocalCharacter?>(null) }
    var busy by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var profiles by remember { mutableStateOf<List<LocalCharacter>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    fun notify(message: Int) { Toast.makeText(context, strings.get(message), Toast.LENGTH_SHORT).show() }
    fun reset() {
        query = ""
        favorites = false
        grid.requestScrollToItem(0)
        focus.clearFocus()
    }
    fun perform(failure: Int = R.string.character_error, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify(failure) }
            finally { busy = false }
        }
    }
    LaunchedEffect(revision) {
        failed = false
        try { profiles = actions.list() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform(R.string.character_import_failed) {
            editing = withContext(Dispatchers.IO) {
                val data = requireNotNull(context.contentResolver.openInputStream(uri)).use(CharacterFiles::read)
                CharacterEdit(imported = data.copy(image = data.image?.let(::characterPortrait)))
            }
        }
    }
    fun export(uri: Uri?, png: Boolean) {
        val item = exporting ?: return
        exporting = null
        if (uri != null) perform {
            withContext(Dispatchers.IO) {
                val bytes = if (png) CharacterFiles.withPortrait(requireNotNull(actions.portrait(item.id)), item.card, item.favorite)
                    else CharacterFiles.export(item.card, item.favorite)
                requireNotNull(context.contentResolver.openOutputStream(uri, CharacterFiles.writeMode)).use { it.write(bytes) }
            }
            notify(R.string.character_exported)
        }
    }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(CharacterFiles.jsonType)) { export(it, false) }
    val png = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(CharacterFiles.pngType)) { export(it, true) }
    val editor = editing
    if (editor != null) {
        CharacterEditor(editor, actions, back = { editing = null }) { saved ->
            editing = null
            if (editor.expected == null || editor.expected.id != saved.id) reset()
            profiles = listOf(saved) + profiles.orEmpty().filterNot { it.id == saved.id }
            revision++
            selected = saved.id
        }
        return
    }
    val matches = remember(profiles, query, favorites) { profiles.orEmpty().matchingCharacters(query, favorites) }
    ToolsPage(strings.get(R.string.identity_title), back, actions = {
        SettingsHeaderIconAction(
            symbol = MiuixIcons.Symbol.File,
            fallbackDrawable = R.drawable.ic_chat_file,
            description = strings.get(R.string.character_import),
            enabled = !busy,
        ) { importer.launch(CharacterFiles.importTypes) }
        AddAction(R.string.character_create, enabled = !busy) { editing = CharacterEdit() }
    }) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
            io.github.bytejuno.thetacore.settings.IdentityTabs(false, !busy, onPersonas)
        }
        if (busy || (profiles == null && !failed)) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (!profiles.isNullOrEmpty()) {
            ThetaSearchField(query, { query = it; grid.requestScrollToItem(0) }, strings.get(R.string.character_search),
                Modifier.padding(horizontal = 14.dp),
                onClear = { query = ""; grid.requestScrollToItem(0); focus.clearFocus() })
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            LazyVerticalGrid(GridCells.Fixed((maxWidth / 164.dp).toInt().coerceIn(2, 4)), state = grid,
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 20.dp, top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!profiles.isNullOrEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        ThetaFilterChip(!favorites, { favorites = false }, strings.get(R.string.character_all))
                        ThetaFilterChip(favorites, { favorites = true }, strings.get(R.string.character_favorites))
                        Text(strings.get(R.string.character_count, matches.size), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (failed || (profiles != null && matches.isEmpty())) item(span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        failed -> SettingsEmptyStateCard(R.drawable.ic_chat_refresh, strings.get(R.string.character_error),
                            strings.get(R.string.character_summary), strings.get(R.string.character_refresh), onAction = { revision++ })
                        profiles.isNullOrEmpty() -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            SettingsEmptyStateCard(R.drawable.ic_settings_persona, strings.get(R.string.character_empty),
                                strings.get(R.string.character_hint), strings.get(R.string.character_create),
                                onAction = { if (!busy) editing = CharacterEdit() })
                            ThetaTextButton(onClick = { importer.launch(CharacterFiles.importTypes) }, enabled = !busy) {
                                Text(strings.get(R.string.character_import))
                            }
                        }
                        else -> SettingsEmptyStateCard(R.drawable.ic_chat_search, strings.get(R.string.character_no_match),
                            strings.get(R.string.character_no_match_hint), strings.get(R.string.chat_search_clear), onAction = ::reset)
                    }
                } else items(matches, key = { it.id }) { item ->
                    CharacterTile(item, actions, !busy, open = { focus.clearFocus(); selected = item.id }, favorite = {
                        perform {
                            val saved = actions.save(item, item.card, !item.favorite, null)
                            revision++
                            if (saved == null) notify(R.string.character_changed)
                        }
                    })
                }
            }
        }
    }
    profiles?.firstOrNull { it.id == selected }?.let { item ->
        CharacterStartSheet(item, actions, dismiss = { selected = null; menu = false }, started = {
            selected = null
            onCharacterStarted()
        }) {
            ThetaIconButton(onClick = { selected = null; editing = CharacterEdit(item) }, enabled = !busy) {
                Icon(painterResource(R.drawable.ic_chat_edit), strings.get(R.string.character_edit))
            }
            Box {
                ThetaIconButton(onClick = { menu = true }, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_session_more), strings.get(R.string.character_export))
                }
                ThetaDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    val file = CharacterFiles.fileName(item.card.name)
                    ThetaMenuItem(text = { Text(strings.get(R.string.character_json)) }, onClick = {
                        menu = false; exporting = item; json.launch(file.first)
                    })
                    if (item.hasPortrait) ThetaMenuItem(text = { Text(strings.get(R.string.character_png)) }, onClick = {
                        menu = false; exporting = item; png.launch(file.second)
                    })
                    ThetaMenuItem(text = { Text(strings.get(R.string.character_delete), color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; selected = null; deleting = item })
                }
            }
        }
    }
    deleting?.let { item ->
        ThetaDialog(title = strings.get(R.string.character_delete), onDismissRequest = { deleting = null },
            confirmLabel = strings.get(R.string.character_delete), dismissLabel = strings.get(R.string.cancel),
            destructive = true, onConfirm = {
                deleting = null
                perform {
                    if (!actions.delete(item)) notify(R.string.character_changed)
                    revision++
                }
            }) { Text(strings.get(R.string.character_delete_detail, item.card.name)) }
    }
}

@Composable
private fun CharacterTile(item: LocalCharacter, actions: CharacterLibraryActions, enabled: Boolean,
    open: () -> Unit, favorite: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val card = item.card
    val portrait by produceState<ByteArray?>(null, item.id, item.revision) {
        value = if (!item.hasPortrait) null else try { actions.portrait(item.id) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }
    val tokens = LocalThetaThemeTokens.current
    val source = remember(item.id) { MutableInteractionSource() }
    SettingsCard(modifier = Modifier.hyperPressScale(enabled, source)) {
        Box(
            Modifier.fillMaxWidth().clickable(
                interactionSource = source,
                indication = if (tokens.hyper) null else LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = open,
            ),
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 20.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CharacterAvatar(card.name, portrait, Modifier.size(64.dp))
                Text(card.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val subtitle = card.tags.take(3).joinToString(strings.get(R.string.character_tag_separator)).ifBlank {
                    card.description.ifBlank { card.scenario.ifBlank { card.author } }
                }
                if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ThetaIconButton(onClick = favorite, modifier = Modifier.align(Alignment.TopEnd), enabled = enabled) {
                Icon(painterResource(R.drawable.ic_character_heart),
                    strings.get(if (item.favorite) R.string.character_unfavorite else R.string.character_favorite),
                    tint = if (item.favorite) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.65f))
            }
        }
    }
}
