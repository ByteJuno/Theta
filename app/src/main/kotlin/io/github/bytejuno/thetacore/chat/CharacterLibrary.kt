package io.github.bytejuno.thetacore.chat

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.CharacterCard
import io.github.bytejuno.thetacore.agent.ledger.CharacterMemory
import io.github.bytejuno.thetacore.agent.ledger.LocalCharacter
import io.github.bytejuno.thetacore.settings.AddAction
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import io.github.bytejuno.thetacore.settings.SettingsHeaderIconAction
import io.github.bytejuno.thetacore.settings.ToolsPage
import io.github.bytejuno.thetacore.settings.settingsContentInset
import io.github.bytejuno.thetacore.settings.settingsGridColumns
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.File

internal class CharacterLibraryActions(
    val list: suspend () -> List<LocalCharacter>,
    val portrait: suspend (String) -> ByteArray?,
    val save: suspend (LocalCharacter?, CharacterCard, Boolean, ByteArray?) -> LocalCharacter?,
    val delete: suspend (LocalCharacter) -> Boolean,
    val start: suspend (LocalCharacter, String, String, String) -> Unit,
    val loadMemory: suspend (String) -> CharacterMemory? = { null },
    val saveMemory: suspend (CharacterMemory, Boolean, String) -> CharacterMemory? = { _, _, _ -> null },
) {
    constructor(owner: ChatSessionOwner) : this(owner::characterLibrary, owner::characterPortrait,
        owner::saveCharacter, owner::deleteCharacter, owner::startCharacter,
        owner::characterMemory, owner::saveCharacterMemory)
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

@Stable
internal class CharacterLibraryState(
    val grid: LazyGridState,
    val portraits: SnapshotStateMap<Pair<String, Long>, ByteArray?>,
    val getQuery: () -> String,
    val setQuery: (String) -> Unit,
    val getFavorites: () -> Boolean,
    val setFavorites: (Boolean) -> Unit,
    val getSelected: () -> String?,
    val setSelected: (String?) -> Unit,
    val getDeleting: () -> LocalCharacter?,
    val setDeleting: (LocalCharacter?) -> Unit,
    val getEditing: () -> CharacterEdit?,
    val setEditing: (CharacterEdit?) -> Unit,
    val getBusy: () -> Boolean,
    val getProfiles: () -> List<LocalCharacter>?,
    val getFailed: () -> Boolean,
    val getMenu: () -> Boolean,
    val setMenu: (Boolean) -> Unit,
    val bumpRevision: () -> Unit,
    val notify: (Int) -> Unit,
    val reset: () -> Unit,
    val perform: (Int, suspend () -> Unit) -> Unit,
    val launchImport: () -> Unit,
    val launchExportJson: (LocalCharacter) -> Unit,
    val launchExportPng: (LocalCharacter) -> Unit,
    val onSaved: (CharacterEdit, LocalCharacter) -> Unit,
) {
    val query: String get() = getQuery()
    val favorites: Boolean get() = getFavorites()
    val selected: String? get() = getSelected()
    val deleting: LocalCharacter? get() = getDeleting()
    val editing: CharacterEdit? get() = getEditing()
    val busy: Boolean get() = getBusy()
    val profiles: List<LocalCharacter>? get() = getProfiles()
    val failed: Boolean get() = getFailed()
    val menu: Boolean get() = getMenu()
}

@Composable
internal fun rememberCharacterLibraryState(actions: CharacterLibraryActions): CharacterLibraryState {
    val context = LocalContext.current
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val grid = rememberLazyGridState()
    val portraits = remember { mutableStateMapOf<Pair<String, Long>, ByteArray?>() }
    var query by rememberSaveable { mutableStateOf(String()) }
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
        query = String()
        favorites = false
        grid.requestScrollToItem(0)
        focus.clearFocus()
    }
    fun perform(failure: Int, block: suspend () -> Unit) {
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
        if (uri != null) perform(R.string.character_error) {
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
    return remember(actions, grid, portraits, strings, context, focus) {
        CharacterLibraryState(
            grid = grid,
            portraits = portraits,
            getQuery = { query },
            setQuery = { query = it },
            getFavorites = { favorites },
            setFavorites = { favorites = it },
            getSelected = { selected },
            setSelected = { selected = it },
            getDeleting = { deleting },
            setDeleting = { deleting = it },
            getEditing = { editing },
            setEditing = { editing = it },
            getBusy = { busy },
            getProfiles = { profiles },
            getFailed = { failed },
            getMenu = { menu },
            setMenu = { menu = it },
            bumpRevision = { revision++ },
            notify = ::notify,
            reset = ::reset,
            perform = ::perform,
            launchImport = { importer.launch(CharacterFiles.importTypes) },
            launchExportJson = { item ->
                exporting = item
                json.launch(CharacterFiles.fileName(item.card.name).first)
            },
            launchExportPng = { item ->
                exporting = item
                png.launch(CharacterFiles.fileName(item.card.name).second)
            },
            onSaved = { editor, saved ->
                editing = null
                if (editor.expected == null || editor.expected.id != saved.id) reset()
                profiles = listOf(saved) + profiles.orEmpty().filterNot { it.id == saved.id }
                revision++
                selected = saved.id
            },
        )
    }
}

@Composable
internal fun CharacterLibraryHeaderActions(state: CharacterLibraryState) {
    val strings = uiStrings()
    SettingsHeaderIconAction(
        symbol = MiuixIcons.Symbol.File,
        fallbackDrawable = R.drawable.ic_chat_file,
        description = strings.get(R.string.character_import),
        enabled = !state.busy,
    ) { state.launchImport() }
    AddAction(R.string.character_create, enabled = !state.busy) { state.setEditing(CharacterEdit()) }
}

@Composable
internal fun CharacterLibraryTabContent(
    state: CharacterLibraryState,
    actions: CharacterLibraryActions,
    onCharacterStarted: () -> Unit,
) {
    val strings = uiStrings()
    val focus = LocalFocusManager.current
    var memoryId by rememberSaveable { mutableStateOf<String?>(null) }
    val profiles = state.profiles
    val matches = remember(profiles, state.query, state.favorites) {
        profiles.orEmpty().matchingCharacters(state.query, state.favorites)
    }
    val sidePadding = settingsContentInset()
    Column(Modifier.fillMaxSize()) {
        if (state.busy || (profiles == null && !state.failed)) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (!profiles.isNullOrEmpty()) {
            ThetaSearchField(
                state.query,
                { state.setQuery(it); state.grid.requestScrollToItem(0) },
                strings.get(R.string.character_search),
                Modifier.padding(horizontal = sidePadding),
                onClear = { state.setQuery(String()); state.grid.requestScrollToItem(0); focus.clearFocus() },
            )
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val contentWidth = (maxWidth - sidePadding * 2).coerceAtLeast(0.dp)
            LazyVerticalGrid(
                GridCells.Fixed(settingsGridColumns(contentWidth, 176.dp)),
                state = state.grid,
                contentPadding = PaddingValues(start = sidePadding, end = sidePadding, bottom = 20.dp, top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!profiles.isNullOrEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        ThetaFilterChip(!state.favorites, { state.setFavorites(false) }, strings.get(R.string.character_all))
                        ThetaFilterChip(state.favorites, { state.setFavorites(true) }, strings.get(R.string.character_favorites))
                        Text(
                            strings.get(R.string.character_count, matches.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (state.failed || (profiles != null && matches.isEmpty())) item(span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        state.failed -> SettingsEmptyStateCard(
                            R.drawable.ic_chat_refresh,
                            strings.get(R.string.character_error),
                            strings.get(R.string.character_summary),
                            strings.get(R.string.character_refresh),
                            onAction = state.bumpRevision,
                        )
                        profiles.isNullOrEmpty() -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            SettingsEmptyStateCard(
                                R.drawable.ic_settings_persona,
                                strings.get(R.string.character_empty),
                                strings.get(R.string.character_hint),
                                strings.get(R.string.character_create),
                                onAction = { if (!state.busy) state.setEditing(CharacterEdit()) },
                            )
                            ThetaTextButton(onClick = state.launchImport, enabled = !state.busy) {
                                Text(strings.get(R.string.character_import))
                            }
                        }
                        else -> SettingsEmptyStateCard(
                            R.drawable.ic_chat_search,
                            strings.get(R.string.character_no_match),
                            strings.get(R.string.character_no_match_hint),
                            strings.get(R.string.chat_search_clear),
                            onAction = state.reset,
                        )
                    }
                } else items(matches, key = { it.id }) { item ->
                    CharacterTile(
                        item = item,
                        actions = actions,
                        portraits = state.portraits,
                        enabled = !state.busy,
                        open = { focus.clearFocus(); state.setSelected(item.id) },
                        favorite = {
                            state.perform(R.string.character_error) {
                                val saved = actions.save(item, item.card, !item.favorite, null)
                                state.bumpRevision()
                                if (saved == null) state.notify(R.string.character_changed)
                            }
                        },
                    )
                }
            }
        }
    }
    profiles?.firstOrNull { it.id == memoryId }?.let { item ->
        CharacterMemorySheet(item, actions) { memoryId = null }
    }
    profiles?.firstOrNull { it.id == state.selected }?.let { item ->
        CharacterStartSheet(
            item,
            actions,
            dismiss = { state.setSelected(null); state.setMenu(false) },
            started = {
                state.setSelected(null)
                onCharacterStarted()
            },
        ) {
            ThetaIconButton(onClick = { state.setSelected(null); state.setEditing(CharacterEdit(item)) }, enabled = !state.busy) {
                Icon(painterResource(R.drawable.ic_chat_edit), strings.get(R.string.character_edit))
            }
            Box {
                ThetaIconButton(onClick = { state.setMenu(true) }, enabled = !state.busy) {
                    Icon(painterResource(R.drawable.ic_session_more), strings.get(R.string.character_export))
                }
                ThetaDropdownMenu(expanded = state.menu, onDismissRequest = { state.setMenu(false) }) {
                    ThetaMenuItem(text = { Text(strings.get(R.string.story_memory)) }, onClick = {
                        state.setMenu(false)
                        state.setSelected(null)
                        memoryId = item.id
                    })
                    ThetaMenuItem(text = { Text(strings.get(R.string.character_json)) }, onClick = {
                        state.setMenu(false); state.launchExportJson(item)
                    })
                    if (item.hasPortrait) ThetaMenuItem(text = { Text(strings.get(R.string.character_png)) }, onClick = {
                        state.setMenu(false); state.launchExportPng(item)
                    })
                    ThetaMenuItem(
                        text = { Text(strings.get(R.string.character_delete), color = MaterialTheme.colorScheme.error) },
                        onClick = { state.setMenu(false); state.setSelected(null); state.setDeleting(item) },
                    )
                }
            }
        }
    }
    state.deleting?.let { item ->
        ThetaDialog(
            title = strings.get(R.string.character_delete),
            onDismissRequest = { state.setDeleting(null) },
            confirmLabel = strings.get(R.string.character_delete),
            dismissLabel = strings.get(R.string.cancel),
            destructive = true,
            onConfirm = {
                state.setDeleting(null)
                state.perform(R.string.character_error) {
                    if (!actions.delete(item)) state.notify(R.string.character_changed)
                    state.bumpRevision()
                }
            },
        ) {
            Column {
                Text(strings.get(R.string.character_delete_detail, item.card.name))
                Text(strings.get(R.string.story_memory_delete_notice))
            }
        }
    }
}

@Composable
internal fun CharacterLibraryScreen(actions: CharacterLibraryActions, back: () -> Unit, onCharacterStarted: () -> Unit, onPersonas: () -> Unit) {
    val strings = uiStrings()
    val state = rememberCharacterLibraryState(actions)
    val editor = state.editing
    var lastEditor by remember { mutableStateOf(editor) }
    SideEffect { if (editor != null) lastEditor = editor }
    io.github.bytejuno.thetacore.ui.theme.ThetaSubpageTransition(
        targetState = editor != null,
        depthOf = { if (it) 1 else 0 },
    ) { isEditing ->
        if (isEditing) {
            val activeEditor = editor ?: lastEditor
            if (activeEditor != null) {
                CharacterEditor(activeEditor, actions, back = { state.setEditing(null) }) { saved ->
                    state.onSaved(activeEditor, saved)
                }
            }
        } else {
            ToolsPage(strings.get(R.string.identity_title), back, actions = { CharacterLibraryHeaderActions(state) }) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                    io.github.bytejuno.thetacore.settings.IdentityTabs(false, !state.busy, onPersonas)
                }
                CharacterLibraryTabContent(state, actions, onCharacterStarted)
            }
        }
    }
}

@Composable
private fun CharacterTile(
    item: LocalCharacter,
    actions: CharacterLibraryActions,
    portraits: SnapshotStateMap<Pair<String, Long>, ByteArray?>,
    enabled: Boolean,
    open: () -> Unit,
    favorite: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val card = item.card
    val key = item.id to item.revision
    val cached = portraits[key]
    val hasCache = key in portraits
    val portrait by produceState(cached, key, item.hasPortrait) {
        if (!item.hasPortrait) {
            value = null
            return@produceState
        }
        if (hasCache) {
            value = cached
            return@produceState
        }
        val loaded = try { actions.portrait(item.id) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        portraits[key] = loaded
        value = loaded
    }
    val tokens = LocalThetaThemeTokens.current
    val source = remember(item.id) { MutableInteractionSource() }
    val subtitle = card.tags.take(3).joinToString(strings.get(R.string.character_tag_separator)).ifBlank {
        card.description.ifBlank { card.scenario.ifBlank { card.author } }
    }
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
            if (tokens.hyper) {
                val cover = rememberPortrait(portrait)
                Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(colors.secondaryContainer)) {
                    if (cover != null) {
                        Image(cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                    } else {
                        StoryAvatar(card.name, null, Modifier.align(Alignment.Center).offset(y = (-16).dp).size(64.dp))
                    }
                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .78f))))
                            .padding(start = 12.dp, end = 12.dp, top = 36.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(card.name, color = Color.White, style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                            color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 20.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CharacterAvatar(card.name, portrait, Modifier.size(64.dp))
                Text(card.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ThetaIconButton(onClick = favorite, modifier = Modifier.align(Alignment.TopEnd), enabled = enabled) {
                Icon(painterResource(R.drawable.ic_character_heart),
                    strings.get(if (item.favorite) R.string.character_unfavorite else R.string.character_favorite),
                    modifier = if (tokens.hyper) Modifier.size(36.dp)
                        .background(colors.surface.copy(alpha = .94f), CircleShape)
                        .padding(7.dp) else Modifier,
                    tint = if (item.favorite) colors.primary else colors.onSurfaceVariant)
            }
        }
    }
}
