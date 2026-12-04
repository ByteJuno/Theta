package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import io.github.bytejuno.thetacore.settings.AddAction
import io.github.bytejuno.thetacore.settings.ItemAction
import io.github.bytejuno.thetacore.settings.ItemMenu
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.memory.*
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun MemoryScreen(host: ThetaApplication, back: () -> Unit) {
    var store by remember { mutableStateOf<MemoryStore?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(host) {
        try { store = requireNotNull(host.hostTools().sessionStore).memories }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val current = store
    if (current != null) MemoryContent(current, back)
    else SettingsPage(uiStrings().get(R.string.memory_title), back) {
        if (failed) Text(uiStrings().get(R.string.memory_storage_error)) else CircularProgressIndicator()
    }
}

private data class MemoryPage(val enabled: Boolean, val usage: MemoryUsage, val items: List<MemoryEntry>, val more: Boolean, val categories: List<String>)

@Composable
internal fun MemoryContent(store: MemoryStore, back: () -> Unit) {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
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
    var content by rememberSaveable { mutableStateOf("") }
    var editCategory by rememberSaveable { mutableStateOf(MemoryUiKeys.GENERAL) }
    var pinned by rememberSaveable { mutableStateOf(false) }
    var deleteId by remember { mutableStateOf<String?>(null) }
    var clear by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    val revision by store.changes.collectAsState()

    LaunchedEffect(store, query, category, offset, revision, reload) {
        loading = true
        loadError = null
        try {
            val result = withContext(Dispatchers.IO) {
                val entries = store.search(query, category.ifBlank { null }, 21, offset)
                MemoryPage(store.enabled(), store.usage(), entries.take(20), entries.size > 20, store.categories())
            }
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
                feedback = success; editing = false; deleteId = null; clear = false; reload++
            } catch (cancelled: CancellationException) { throw cancelled }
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
    val isDark = colors.surface.luminance() < 0.5f
    val fieldColor = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    if (editing) {
        SettingsPage(strings.get(if (editingId == null) R.string.memory_add else R.string.memory_edit),
            { editing = false; error = null }, canGoBack = !busy) {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(content, { if (it.length <= MemoryStore.MAX_CONTENT_CHARS) content = it },
                        Modifier.fillMaxWidth().testTag(MemoryUiKeys.CONTENT), enabled = !busy,
                        shape = RoundedCornerShape(14.dp),
                        label = { Text(strings.get(R.string.memory_content)) }, minLines = 3,
                        supportingText = { Text(strings.get(R.string.memory_length, content.length, MemoryStore.MAX_CONTENT_CHARS)) })
                    OutlinedTextField(editCategory, { if (it.length <= 64) editCategory = it },
                        Modifier.fillMaxWidth().testTag(MemoryUiKeys.CATEGORY), enabled = !busy, singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        label = { Text(strings.get(R.string.memory_category)) })
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(pinned, { pinned = it }, enabled = !busy)
                            Text(strings.get(R.string.memory_pinned), Modifier.weight(1f))
                        }
                        Text(
                            strings.get(R.string.memory_pinned_help),
                            Modifier.padding(start = 12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    error?.let { Text(strings.get(it), color = colors.error, style = MaterialTheme.typography.bodySmall) }
                    Button(onClick = { mutate { store.save(content, storedCategory(editCategory), pinned, id = editingId) } },
                        enabled = !busy && content.isNotBlank() && editCategory.isNotBlank(),
                        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(strings.get(R.string.memory_save))
                    }
                }
            }
        }
        return
    }
    fun startAdd() {
        editingId = null; content = ""; editCategory = generalLabel; pinned = false; error = null; editing = true
    }
    val hasAnyMemories = (page?.usage?.count ?: 0) > 0
    SettingsPage(strings.get(R.string.memory_title), back, canGoBack = !busy, headerAction = {
        if (loading || hasAnyMemories || query.isNotBlank() || category.isNotBlank()) {
            AddAction(R.string.memory_add, enabled = page != null && !busy, onClick = ::startAdd)
        }
    }) {
        if (!loading && !hasAnyMemories && query.isBlank() && category.isBlank() && page != null) {
            SettingsEmptyStateCard(
                icon = R.drawable.ic_settings_memory,
                title = strings.get(R.string.settings_memory_empty_title),
                message = strings.get(R.string.settings_memory_empty_hint),
                actionLabel = strings.get(R.string.memory_add),
                actionEnabled = !busy,
                onAction = ::startAdd,
            )
        }
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = tokens.pageInset, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(strings.get(R.string.memory_enabled), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    page?.let {
                        val usageLabel = if (it.usage.count == 0) {
                            strings.get(R.string.memory_usage_simple, it.usage.count, MemoryStore.MAX_ENTRIES)
                        } else {
                            strings.get(R.string.memory_usage, it.usage.count, MemoryStore.MAX_ENTRIES, (it.usage.bytes + 1023) / 1024)
                        }
                        Text(
                            usageLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                ThetaSwitch(page?.enabled ?: false, { value -> mutate { store.setEnabled(value) } },
                    enabled = page != null && !busy && !loading, modifier = Modifier.testTag(MemoryUiKeys.ENABLED))
            }
            SettingsCardDivider()
            Text(
                strings.get(R.string.memory_description),
                Modifier.fillMaxWidth().padding(tokens.pageInset),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        if (hasAnyMemories || query.isNotBlank() || category.isNotBlank()) {
            OutlinedTextField(
                query,
                { if (it.length <= MemoryStore.MAX_QUERY_CHARS) { query = it; offset = 0 } },
                Modifier.fillMaxWidth().testTag(MemoryUiKeys.SEARCH),
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp)) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = fieldColor,
                    unfocusedContainerColor = fieldColor,
                    unfocusedBorderColor = colors.outlineVariant.copy(alpha = 0.7f),
                ),
                label = { Text(strings.get(R.string.memory_search)) },
            )
        }
        page?.categories?.takeIf { it.isNotEmpty() }?.let { categories ->
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(categories, key = { it }) { name ->
                    FilterChip(selected = category == name, onClick = {
                        category = if (category == name) "" else name
                        offset = 0
                    }, label = { Text(displayCategory(name)) })
                }
            }
        }
        (error ?: loadError)?.let {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(strings.get(it), color = colors.error, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { error = null; loadError = null; reload++ }, enabled = !busy) { Text(strings.get(R.string.memory_retry)) }
                }
            }
        }
        feedback?.let {
            Text(strings.get(it), Modifier.padding(horizontal = 6.dp).testTag(MemoryUiKeys.FEEDBACK),
                style = MaterialTheme.typography.bodySmall, color = colors.primary)
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (page?.items?.isEmpty() == true && (hasAnyMemories || query.isNotBlank() || category.isNotBlank())) {
            SettingsEmptyStateCard(
                icon = R.drawable.ic_settings_memory,
                title = strings.get(when {
                    query.isNotBlank() -> R.string.settings_memory_no_matches
                    category.isNotBlank() -> R.string.settings_memory_empty_category
                    else -> R.string.settings_memory_empty_title
                }),
                message = strings.get(if (query.isNotBlank() || category.isNotBlank()) R.string.settings_memory_filter_hint
                    else R.string.settings_memory_empty_hint),
                actionLabel = if (query.isBlank() && category.isBlank()) strings.get(R.string.memory_add) else null,
                actionEnabled = page != null && !busy,
                onAction = ::startAdd,
            )
        }
        if (!loading && page?.items?.isNotEmpty() == true) {
            SettingsCard {
                page?.items?.forEachIndexed { index, item ->
                    key(item.id) {
                        if (index > 0) SettingsCardDivider()
                        Row(
                            Modifier.fillMaxWidth().padding(start = tokens.pageInset, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).testTag(MemoryUiKeys.ENTRY).clickable(enabled = !busy, onClickLabel = strings.get(R.string.memory_edit)) {
                                editingId = item.id; content = item.content; editCategory = displayCategory(item.category)
                                pinned = item.pinned; error = null; editing = true
                            }.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(displayCategory(item.category), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                                Text(item.content, style = MaterialTheme.typography.bodyLarge)
                                if (item.pinned) Text(strings.get(R.string.memory_pinned_badge), style = MaterialTheme.typography.labelSmall, color = colors.primary)
                                Text(strings.get(R.string.memory_source, item.sourceSessionId ?: strings.get(R.string.memory_manual)),
                                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            }
                            ItemMenu(strings.get(R.string.item_actions, displayCategory(item.category)), listOf(
                                ItemAction(if (item.pinned) R.string.memory_unpin else R.string.memory_pin, !busy) { mutate { store.pin(item.id, !item.pinned) } },
                                ItemAction(R.string.memory_delete, !busy) { deleteId = item.id },
                            ))
                        }
                    }
                }
            }
        }
        if (offset > 0 || page?.more == true) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (offset > 0) OutlinedButton(onClick = { offset -= 20 }, enabled = !loading && !busy) { Text(strings.get(R.string.memory_previous)) }
                if (page?.more == true) OutlinedButton(onClick = { offset += 20 }, enabled = !loading && !busy) { Text(strings.get(R.string.memory_next)) }
            }
        }
        if ((page?.usage?.count ?: 0) > 0) TextButton(onClick = { clear = true }, enabled = !busy,
            modifier = Modifier.fillMaxWidth()) { Text(strings.get(R.string.memory_clear)) }
    }
    if (clear || deleteId != null) ThetaPageWindow { AlertDialog(onDismissRequest = { if (!busy) { clear = false; deleteId = null } },
        title = { Text(strings.get(if (clear) R.string.memory_clear else R.string.memory_delete)) },
        text = { Column { Text(strings.get(if (clear) R.string.memory_clear_confirm else R.string.memory_delete_confirm))
            error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) } } },
        confirmButton = { TextButton(enabled = !busy, onClick = {
            val all = clear; val id = deleteId
            mutate(R.string.memory_deleted) { if (all) store.clear() else store.delete(requireNotNull(id)) }
        }) { Text(strings.get(R.string.memory_confirm)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = { clear = false; deleteId = null }) { Text(strings.get(R.string.memory_cancel)) } }) }
}
