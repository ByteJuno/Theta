package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.settings.SettingsTabBody
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaRowArrow
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import io.github.bytejuno.thetacore.settings.AddAction
import io.github.bytejuno.thetacore.settings.ItemAction
import io.github.bytejuno.thetacore.settings.ItemMenu
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsHintText
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.memory.*
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsFilterBar
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun MemoryScreen(host: ThetaApplication, back: () -> Unit) {
    var showBriefs by rememberSaveable { mutableStateOf(false) }
    if (showBriefs) {
        BriefSettings(host) { showBriefs = false }
        return
    }
    var store by remember { mutableStateOf<MemoryStore?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(host) {
        try { store = requireNotNull(host.hostTools().sessionStore).memories }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val current = store
    if (current != null) MemoryContent(current, back,
        resolveSessionTitle = { id -> requireNotNull(host.hostTools().sessionStore).sessionPreview(id).title },
        extractRecent = { host.memoriesExtractor().extractFromRecentSessions() },
        consolidate = { host.memoriesExtractor().consolidateMemories() },
        proposals = host.learningProposals,
        openBriefs = { showBriefs = true },
        reflectToProposals = { host.memoriesExtractor().reviewRecentSessionsToProposals() })
    else SettingsPage(uiStrings().get(R.string.memory_title), back) {
        if (failed) Text(uiStrings().get(R.string.memory_storage_error),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        else ThetaLinearProgress(Modifier.fillMaxWidth())
    }
}

internal fun memoryBlockLabel(key: String) = when (key) {
    MemoryUiKeys.USER_PROFILE -> R.string.memory_user_profile
    MemoryUiKeys.PREFERENCES -> R.string.memory_preferences
    else -> R.string.memory_active_context
}

private data class MemoryFilter(val query: String?, val category: String, val offset: Int)

private data class MemoryPage(val filter: MemoryFilter, val enabled: Boolean, val usage: MemoryUsage, val items: List<MemoryEntry>, val more: Boolean,
    val categories: List<String>, val blocks: List<MemoryBlock>, val history: List<MemoryBlockHistory>,
    val autoExtract: Boolean, val sessionTitles: Map<String, String>)

private const val CategoryLimit = 64

private fun validMemoryDraft(content: String, category: String) =
    content.length <= MemoryStore.MAX_CONTENT_CHARS && category.length <= CategoryLimit &&
        content.isNotBlank() && category.isNotBlank()

// Keep oversized edits correctable, but never put an unbounded paste into the activity Bundle.
// Restore a blank (unsavable) field rather than an older value or a truncated prefix.
internal val memoryFieldSaver = Saver<String, String>(
    save = { if (it.length <= 32_768) it else String() },
    restore = { it },
)

private sealed interface MemoryRoute {
    data object List : MemoryRoute
    data object Proposals : MemoryRoute
    data object Preview : MemoryRoute
    data object EditItem : MemoryRoute
    data class History(val key: String) : MemoryRoute
    data class EditBlock(val key: String) : MemoryRoute
}

@Composable
internal fun MemoryContent(store: MemoryStore, back: () -> Unit) = MemoryContent(store, back, resolveSessionTitle = { null })

@Composable
internal fun MemoryContent(store: MemoryStore, back: () -> Unit,
    resolveSessionTitle: suspend (String) -> String?,
    extractRecent: (suspend () -> MemoryMaintenanceResult)? = null,
    consolidate: (suspend () -> MemoryMaintenanceResult)? = null,
    proposals: LearningProposalCoordinator? = null,
    openBriefs: (() -> Unit)? = null,
    reflectToProposals: (suspend () -> MemoryMaintenanceResult)? = null) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(MemoryTab.RECORDS) }
    var query by rememberSaveable(stateSaver = memoryFieldSaver) { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var offset by rememberSaveable { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<MemoryPage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<Int?>(null) }
    var loadError by remember { mutableStateOf<Int?>(null) }
    var feedback by remember { mutableStateOf<Int?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var content by rememberSaveable(stateSaver = memoryFieldSaver) { mutableStateOf("") }
    var editCategory by rememberSaveable(stateSaver = memoryFieldSaver) { mutableStateOf(MemoryUiKeys.GENERAL) }
    var pinned by rememberSaveable { mutableStateOf(false) }
    var deleteId by remember { mutableStateOf<String?>(null) }
    var clear by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var blockKey by rememberSaveable { mutableStateOf<String?>(null) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var blockText by rememberSaveable { mutableStateOf("") }
    var original by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var showProposals by rememberSaveable { mutableStateOf(false) }
    val proposalBook = proposals?.store?.data?.collectAsState(initial = LearningProposalBook())?.value
    var maintenance by remember { mutableStateOf<MemoryMaintenanceResult?>(null) }
    val revision by store.changes.collectAsState()

    // Null means over limit, not an empty query. Keep the other tabs current without
    // fetching entries or resolving source sessions for an invalid search.
    val filter = MemoryFilter(query.takeIf { it.length <= MemoryStore.MAX_QUERY_CHARS }, category, offset)
    LaunchedEffect(store, filter, revision, reload, blockKey) {
        val selectedKey = blockKey
        loading = true
        loadError = null
        try {
            if (!filter.query.isNullOrBlank() && page?.filter?.query != filter.query) delay(180)
            val result = withContext(Dispatchers.IO) {
                val entries = filter.query?.let { store.search(it, filter.category.ifBlank { null }, 21, filter.offset) }.orEmpty()
                val visible = entries.take(20)
                val titles = visible.mapNotNull { it.sourceSessionId }.distinct().mapNotNull { id ->
                    ensureActive()
                    try { resolveSessionTitle(id)?.takeIf { it.isNotBlank() }?.let { id to it } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }.toMap()
                MemoryPage(filter, store.enabled(), store.usage(), visible, entries.size > 20, store.categories(),
                    store.blocks(), selectedKey?.let { store.blockHistory(it) }.orEmpty(), store.autoExtractEnabled(), titles)
            }
            if (query.takeIf { it.length <= MemoryStore.MAX_QUERY_CHARS } != filter.query ||
                category != filter.category || offset != filter.offset) return@LaunchedEffect
            if (category.isNotEmpty() && category !in result.categories) {
                category = ""
                offset = 0
            } else if (result.items.isEmpty() && offset > 0) offset = (offset - 20).coerceAtLeast(0)
            else page = result
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: IllegalArgumentException) { page = null; loadError = R.string.memory_input_error }
        catch (_: Exception) { page = null; loadError = R.string.memory_storage_error }
        finally { loading = false }
    }

    fun mutate(success: Int = R.string.memory_saved, action: () -> Unit) {
        if (busy) return
        busy = true; error = null; feedback = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                feedback = success; editing = false; deleteId = null; clear = false
                showHistory = false; blockKey = null; reload++
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: StaleBlockEdit) { error = R.string.memory_changed; reload++ }
            catch (_: MemoryCapacityException) { error = R.string.memory_capacity_error }
            catch (_: IllegalArgumentException) { error = R.string.memory_input_error }
            catch (_: Exception) { error = R.string.memory_storage_error }
            finally { busy = false }
        }
    }
    val generalLabel = strings.get(R.string.memory_category_general)
    fun displayCategory(raw: String): String = if (raw == MemoryUiKeys.GENERAL) generalLabel else raw
    fun storedCategory(input: String): String =
        if (input.trim() == generalLabel) MemoryUiKeys.GENERAL else input.trim()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    fun blockTitle(key: String) = strings.get(memoryBlockLabel(key))
    fun maintain(action: suspend () -> MemoryMaintenanceResult) {
        if (busy) return
        busy = true; maintenance = null; feedback = null; error = null
        scope.launch {
            try { maintenance = withContext(Dispatchers.IO) { action() }; reload++ }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { maintenance = MemoryMaintenanceResult(failed = true) }
            finally { busy = false }
        }
    }
    fun startAdd() {
        editingId = null; content = ""; editCategory = generalLabel; pinned = false; error = null; editing = true
    }
    val hasAnyMemories = (page?.usage?.count ?: 0) > 0
    val memoryEnabled = page?.enabled == true
    var lastBlockKey by remember { mutableStateOf<String?>(null) }
    SideEffect { if (blockKey != null) lastBlockKey = blockKey }
    val memoryRoute: MemoryRoute = when {
        showProposals && proposals != null -> MemoryRoute.Proposals
        preview -> MemoryRoute.Preview
        editing -> MemoryRoute.EditItem
        showHistory && blockKey != null -> MemoryRoute.History(requireNotNull(blockKey))
        blockKey != null -> MemoryRoute.EditBlock(requireNotNull(blockKey))
        else -> MemoryRoute.List
    }
    io.github.bytejuno.thetacore.ui.theme.ThetaSubpageTransition(
        targetState = memoryRoute,
        depthOf = { when (it) { MemoryRoute.List -> 0; is MemoryRoute.History -> 2; else -> 1 } },
    ) { activeRoute ->
        when (activeRoute) {
            MemoryRoute.Proposals -> if (proposals != null) {
                LearningProposalsScreen(proposals) { showProposals = false; reload++ }
            }
            MemoryRoute.Preview ->
                MemoryPreview(store, revision, page?.enabled, loadError, ::blockTitle, ::displayCategory) { preview = false }
            MemoryRoute.EditItem -> {
                val contentLong = content.length > MemoryStore.MAX_CONTENT_CHARS
                val categoryLong = editCategory.length > CategoryLimit
                SettingsPage(strings.get(if (editingId == null) R.string.memory_add else R.string.memory_edit),
                    { editing = false; error = null }, canGoBack = !busy) {
                    SettingsCard {
                        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            ThetaTextField(content, { content = it; error = null },
                                Modifier.fillMaxWidth().testTag(MemoryUiKeys.CONTENT), enabled = !busy,
                                label = { Text(strings.get(R.string.memory_content)) }, minLines = 3, maxLines = 8, isError = contentLong,
                                supportingText = { Text(strings.get(R.string.memory_length, content.length, MemoryStore.MAX_CONTENT_CHARS)) })
                            ThetaTextField(editCategory, { editCategory = it; error = null },
                                Modifier.fillMaxWidth().testTag(MemoryUiKeys.CATEGORY), enabled = !busy, singleLine = true,
                                label = { Text(strings.get(R.string.memory_category)) }, isError = categoryLong,
                                supportingText = if (categoryLong) ({ Text(strings.get(R.string.memory_length, editCategory.length, CategoryLimit)) }) else null)
                        }
                        SettingsCardDivider(insetStart = 0.dp)
                        SettingsSwitchRow(strings.get(R.string.memory_pinned), pinned, { pinned = it },
                            subtitle = strings.get(R.string.memory_pinned_help), enabled = !busy)
                        SettingsCardDivider(insetStart = 0.dp)
                        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            error?.let { Text(strings.get(it), color = colors.error, style = MaterialTheme.typography.bodySmall) }
                            ThetaPrimaryButton(onClick = {
                                val draft = content
                                val label = editCategory
                                if (busy || !editing || !validMemoryDraft(draft, label)) return@ThetaPrimaryButton
                                val id = editingId
                                val pin = pinned
                                val group = storedCategory(label)
                                mutate { store.save(draft, group, pin, id = id) }
                            }, enabled = !busy && validMemoryDraft(content, editCategory),
                                cornerRadius = thetaCorner(Corner.TILE), modifier = Modifier.fillMaxWidth()) {
                                Text(strings.get(R.string.memory_save))
                            }
                        }
                    }
                }
            }
            is MemoryRoute.History -> {
                val activeKey = activeRoute.key
                MemoryHistory(
                    title = blockTitle(activeKey),
                    current = page?.blocks?.firstOrNull { it.key == activeKey },
                    history = page?.history.orEmpty().filter { it.key == activeKey },
                    dirty = blockText != original.orEmpty(),
                    busy = busy,
                    error = error ?: loadError,
                    back = { showHistory = false; error = null },
                    restore = { snapshot, currentRevision ->
                        mutate(R.string.memory_history_restored) {
                            if (!store.rollbackBlock(activeKey, snapshot.snapshotId, currentRevision)) throw StaleBlockEdit()
                        }
                    },
                )
            }
            is MemoryRoute.EditBlock -> {
                val activeKey = activeRoute.key.ifEmpty { lastBlockKey.orEmpty() }
                val current = page?.blocks?.firstOrNull { it.key == activeKey }?.content
                MemoryBlockEditor(blockTitle(activeKey), blockText, original, current, page?.history.orEmpty().filter { it.key == activeKey }, busy, page != null && !loading,
                    error ?: loadError, change = { blockText = it },
                    useLatest = { original = current; blockText = current.orEmpty(); error = null },
                    openHistory = { showHistory = true; error = null },
                    back = { blockKey = null; error = null }, save = { baseline, draft ->
                        mutate { if (!store.editBlock(activeKey, baseline, draft)) throw StaleBlockEdit() }
                    })
            }
            MemoryRoute.List -> SettingsPage(strings.get(R.string.memory_title), back, canGoBack = !busy, headerAction = {
                if (tab == MemoryTab.RECORDS && page != null) {
                    AddAction(R.string.memory_add, enabled = !busy, onClick = ::startAdd)
                }
            }) {
            SettingsFilterBar(MemoryTab.entries, tab, { strings.get(it.label) }) { tab = it }
            SettingsCard {
                SettingsSwitchRow(
                    title = strings.get(R.string.memory_enabled),
                    subtitle = page?.takeIf { it.usage.count > 0 || it.blocks.any { block -> block.content.isNotBlank() } }
                        ?.let { strings.get(R.string.memory_tier_usage,
                        it.blocks.count { block -> block.content.isNotBlank() }, it.usage.count, (it.usage.bytes + 1023) / 1024) },
                    checked = page?.enabled ?: false,
                    onCheckedChange = { value -> mutate { store.setEnabled(value) } },
                    enabled = page != null && !busy && !loading,
                    switchModifier = Modifier.testTag(MemoryUiKeys.ENABLED),
                )
                SettingsCardDivider()
                SettingsLink(strings.get(R.string.memory_preview_title), null,
                    enabled = page != null && !busy) { preview = true }
                if (openBriefs != null) {
                    SettingsCardDivider()
                    SettingsLink(strings.get(R.string.focus_title), null, enabled = !busy) { openBriefs() }
                }
            }
            (error ?: loadError)?.let {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(strings.get(it), Modifier.weight(1f), color = colors.error, style = MaterialTheme.typography.bodySmall)
                    ThetaTextButton(onClick = { error = null; loadError = null; reload++ }, enabled = !busy) { Text(strings.get(R.string.memory_retry)) }
                }
            }
            feedback?.let {
                Text(strings.get(it), Modifier.padding(horizontal = 6.dp).testTag(MemoryUiKeys.FEEDBACK),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (loading) ThetaLinearProgress(Modifier.fillMaxWidth())
            SettingsTabBody(tab) {
                when (tab) {
                    MemoryTab.PROFILE -> {
                        SettingsCard {
                            CORE_BLOCK_KEYS.forEachIndexed { index, key ->
                                if (index > 0) SettingsCardDivider()
                                val block = page?.blocks?.firstOrNull { it.key == key }
                                val blockSource = remember { MutableInteractionSource() }
                                Row(Modifier.fillMaxWidth()
                                    .thetaPress(!busy && page != null, blockSource)
                                    .clickable(interactionSource = blockSource, indication = if (tokens.hyper) null else androidx.compose.material3.ripple(), enabled = !busy && page != null) {
                                    original = block?.content; blockText = original.orEmpty(); error = null; blockKey = key
                                }.heightIn(min = 48.dp).padding(tokens.pageInset).testTag(MemoryUiKeys.BLOCK_PREFIX + key),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(blockTitle(key), style = MaterialTheme.typography.bodyLarge)
                                        block?.content?.takeIf { it.isNotBlank() }?.let { body ->
                                            Text(body, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                                                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        }
                                    }
                                    ThetaRowArrow()
                                }
                            }
                        }
                    }
                    MemoryTab.MANAGE -> {
                        SettingsCard {
                            SettingsSwitchRow(strings.get(R.string.memory_auto_extract), memoryEnabled && page?.autoExtract == true,
                                { value -> mutate { store.setAutoExtractEnabled(value) } }, enabled = memoryEnabled && !busy && !loading,
                                subtitle = if (page?.enabled == false) strings.get(R.string.memory_extraction_paused) else null,
                                switchModifier = Modifier.testTag(MemoryUiKeys.AUTO_EXTRACT))
                            if (proposals != null && proposalBook != null) {
                                SettingsCardDivider()
                                SettingsSwitchRow(
                                    strings.get(R.string.learning_approval_mode_title),
                                    proposalBook.requireApprovalForAutoExtract,
                                    { value ->
                                        scope.launch {
                                            runCatching { withContext(Dispatchers.IO) { proposals.store.setRequireApprovalForAutoExtract(value) } }
                                        }
                                    },
                                    enabled = memoryEnabled && page?.autoExtract == true && !busy && !loading,
                                    subtitle = strings.get(R.string.learning_approval_mode_hint),
                                    switchModifier = Modifier.testTag(MemoryUiKeys.APPROVAL_SWITCH),
                                )
                                SettingsCardDivider()
                                val pendingCount = proposalBook.pendingCount
                                Box(Modifier.testTag(MemoryUiKeys.PROPOSALS_LINK)) {
                                    SettingsLink(
                                        strings.get(R.string.learning_proposals_title),
                                        if (pendingCount > 0) strings.get(R.string.learning_proposals_pending_count, pendingCount)
                                        else null,
                                        enabled = !busy,
                                    ) { showProposals = true }
                                }
                            }
                            SettingsCardDivider()
                            Text(
                                strings.get(R.string.memory_description),
                                Modifier.fillMaxWidth().padding(tokens.pageInset),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        SettingsCard {
                            Column(Modifier.padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ThetaSecondaryButton(onClick = { maintain { extractRecent?.invoke() ?: MemoryMaintenanceResult(unavailable = true) } }, enabled = !busy && memoryEnabled) {
                                        Text(strings.get(R.string.memory_extract_recent))
                                    }
                                    if (reflectToProposals != null) {
                                        ThetaSecondaryButton(onClick = { maintain { reflectToProposals.invoke() } }, enabled = !busy && memoryEnabled) {
                                            Text(strings.get(R.string.learning_reflect_button))
                                        }
                                    }
                                    ThetaSecondaryButton(onClick = { maintain { consolidate?.invoke() ?: MemoryExtractor(store).consolidateMemories() } }, enabled = !busy && page != null) {
                                        Text(strings.get(R.string.memory_consolidate))
                                    }
                                }
                                if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
                                maintenance?.let { result ->
                                    Text(when {
                                        result.failed -> strings.get(R.string.memory_maintenance_failed)
                                        result.unavailable -> strings.get(R.string.memory_maintenance_unavailable)
                                        result.proposed > 0 && result.changed == 0 -> strings.get(R.string.learning_maintenance_proposed, result.proposed)
                                        else -> strings.get(R.string.memory_maintenance_done, result.changed + result.proposed)
                                    }, Modifier.testTag(MemoryUiKeys.MAINTENANCE_FEEDBACK), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    MemoryTab.RECORDS -> {
                        if (hasAnyMemories || query.isNotEmpty() || category.isNotBlank()) {
                            ThetaSearchField(
                                query,
                                { query = it; offset = 0 },
                                strings.get(R.string.memory_search),
                                Modifier.testTag(MemoryUiKeys.SEARCH),
                            )
                        }
                        if (filter.query == null) {
                            Text(strings.get(R.string.memory_length, query.length, MemoryStore.MAX_QUERY_CHARS),
                                style = MaterialTheme.typography.bodySmall, color = colors.error)
                        }
                        page?.categories?.takeIf { it.size > 1 || category.isNotBlank() }?.let { categories ->
                            MemoryCategories(categories, category, ::displayCategory) { category = it; offset = 0 }
                        }
                        if (filter.query == null || page?.filter != filter || loading) return@SettingsTabBody
                        if (page?.items?.isEmpty() == true) {
                            SettingsHintText(strings.get(when {
                                query.isNotBlank() -> R.string.settings_memory_no_matches
                                category.isNotBlank() -> R.string.settings_memory_empty_category
                                else -> R.string.settings_memory_empty_title
                            }))
                        }
                        if (page?.items?.isNotEmpty() == true) {
                            SettingsCard {
                                page?.items?.forEachIndexed { index, item ->
                                    key(item.id) {
                                        if (index > 0) SettingsCardDivider()
                                        Row(
                                            Modifier.fillMaxWidth().padding(start = tokens.pageInset, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            val entrySource = remember { MutableInteractionSource() }
                                            Column(Modifier.weight(1f).testTag(MemoryUiKeys.ENTRY)
                                                .thetaPress(!busy, entrySource)
                                                .clickable(interactionSource = entrySource, indication = if (tokens.hyper) null else androidx.compose.material3.ripple(), enabled = !busy, onClickLabel = strings.get(R.string.memory_edit)) {
                                                editingId = item.id; content = item.content; editCategory = displayCategory(item.category)
                                                pinned = item.pinned; error = null; editing = true
                                            }.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(item.content, style = MaterialTheme.typography.bodyLarge)
                                                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    if (item.pinned) SettingsStatusBadge(strings.get(R.string.memory_pinned_badge), positive = true)
                                                    if (item.category != category && item.category != MemoryUiKeys.GENERAL) {
                                                        Text(displayCategory(item.category), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                                    }
                                                    item.sourceSessionId?.let { page?.sessionTitles?.get(it) }?.let { title ->
                                                        Text(strings.get(R.string.memory_source, title),
                                                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                                    }
                                                    Text(strings.get(R.string.memory_importance, item.importance), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                                    item.expiresAt?.let { expires ->
                                                        Text(strings.get(R.string.memory_expires_days, ((expires - System.currentTimeMillis()).coerceAtLeast(0) + 86_399_999) / 86_400_000),
                                                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                                    }
                                                }
                                            }
                                            ItemMenu(strings.get(R.string.item_actions, displayCategory(item.category)), listOf(
                                                ItemAction(if (item.pinned) R.string.memory_unpin else R.string.memory_pin, !busy) { mutate { store.pin(item.id, !item.pinned) } },
                                                ItemAction(R.string.memory_edit, !busy) {
                                                    editingId = item.id; content = item.content; editCategory = displayCategory(item.category)
                                                    pinned = item.pinned; error = null; editing = true
                                                },
                                                ItemAction(R.string.memory_delete, !busy) { deleteId = item.id },
                                            ))
                                        }
                                    }
                                }
                            }
                        }
                        if (offset > 0 || page?.more == true) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (offset > 0) ThetaSecondaryButton(onClick = { offset -= 20 }, enabled = !loading && !busy) { Text(strings.get(R.string.memory_previous)) }
                                if (page?.more == true) ThetaSecondaryButton(onClick = { offset += 20 }, enabled = !loading && !busy) { Text(strings.get(R.string.memory_next)) }
                            }
                        }
                    }
                }
            }
            if (tab == MemoryTab.MANAGE && (hasAnyMemories || page?.blocks?.isNotEmpty() == true)) ThetaTextButton(
                onClick = { clear = true },
                enabled = !busy && !loading,
                contentColor = colors.error,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(strings.get(R.string.memory_clear)) }
        }
        }
    }
    if (clear || deleteId != null) ThetaDialog(
        title = strings.get(if (clear) R.string.memory_clear else R.string.memory_delete),
        onDismissRequest = { if (!busy) { clear = false; deleteId = null } },
        confirmLabel = strings.get(R.string.memory_confirm),
        onConfirm = {
            val all = clear; val id = deleteId
            mutate(R.string.memory_deleted) { if (all) store.clear() else store.delete(requireNotNull(id)) }
        },
        confirmEnabled = !busy,
        dismissLabel = strings.get(R.string.memory_cancel),
        onDismiss = { clear = false; deleteId = null },
        dismissEnabled = !busy,
        destructive = true,
    ) {
        Text(strings.get(if (clear) R.string.memory_clear_confirm else R.string.memory_delete_confirm))
        error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
    }
}

private enum class MemoryTab(val label: Int) {
    RECORDS(R.string.memory_tab_records),
    PROFILE(R.string.memory_tab_profile),
    MANAGE(R.string.memory_tab_manage),
}
