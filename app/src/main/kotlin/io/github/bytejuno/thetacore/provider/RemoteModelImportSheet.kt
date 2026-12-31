package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.openai.DiscoveredModel
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.*
import top.yukonga.miuix.kmp.utils.overScrollVertical

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RemoteModelImportSheet(
    ids: List<String>,
    added: Set<String>,
    protocol: String,
    providerName: String,
    endpoint: String,
    enabled: Boolean,
    close: () -> Unit,
    add: (List<String>) -> Unit,
) = RemoteModelImportSheet(ids, added, protocol, providerName, endpoint, enabled, close, emptyMap(), add)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RemoteModelImportSheet(
    ids: List<String>,
    added: Set<String>,
    protocol: String,
    providerName: String,
    endpoint: String,
    enabled: Boolean,
    close: () -> Unit,
    discovered: Map<String, DiscoveredModel>,
    add: (List<String>) -> Unit,
    onAddWithReasoning: ((List<String>, List<String>?) -> Unit)? = null,
    community: CommunityProvider? = null,
    appending: Boolean = false,
) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val candidates = remember(ids, added, discovered) {
        RemoteCandidates(ids, added, discovered.mapValues { it.value.displayName?.takeIf(::validProfileDisplayName) })
    }
    var query by remember { mutableStateOf(String()) }
    var hideAdded by remember { mutableStateOf(true) }
    var hideNonChat by remember { mutableStateOf(true) }
    var reviewing by remember(candidates) { mutableStateOf(false) }
    var selected by remember(candidates) { mutableStateOf(emptySet<String>()) }
    var reasoningExpanded by remember { mutableStateOf(false) }
    var selectedReasoningLevels by remember(protocol) { mutableStateOf<List<String>>(emptyList()) }
    val chosen = remember(candidates, selected) { candidates.chosen(selected) }
    val protocolLevels = remember(protocol, chosen, community, appending) {
        val protocols = if (community == null || appending || chosen.isEmpty()) listOf(protocol)
            else chosen.map { community.details[it]?.protocolOverride ?: protocol }.distinct()
        protocols.map(::protocolReasoningLevelOptions).reduce { options, allowed -> options.filter { it in allowed } }
    }
    LaunchedEffect(protocolLevels) {
        selectedReasoningLevels = selectedReasoningLevels.filter { it in protocolLevels }
    }
    val results = remember(candidates, query, hideAdded, hideNonChat) { candidates.results(query, hideAdded, hideNonChat) }
    // Existing connections keep their own protocol, regardless of the catalog offer.
    val routes = remember(community, appending, candidates, protocol) {
        if (community == null || appending) emptyMap() else candidates.models.associateWith {
            community.details[it]?.protocolOverride ?: protocol
        }
    }
    val protocols = remember(routes) { routes.values.distinct() }
    var filter by remember(routes) { mutableStateOf<String?>(null) }
    val counts = remember(results, routes) { results.groupingBy { routes[it] }.eachCount() }
    val visible = remember(reviewing, chosen, results, routes, filter) {
        when {
            reviewing -> chosen
            filter == null -> results
            else -> results.filter { routes[it] == filter }
        }
    }
    val selectable = remember(visible, added) { visible.filterNotTo(linkedSetOf()) { it in added } }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val remaining = candidates.capacity - selected.size
    LaunchedEffect(query, hideAdded, hideNonChat, reviewing, filter) { list.scrollToItem(0) }
    fun select(next: Set<String>) {
        if (next.size > candidates.capacity) return
        selected = next
        if (next.isEmpty()) reviewing = false
    }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaSheetHeader(community?.name ?: strings.get(R.string.model_remote_title), close)
            if (!reviewing) DirectorySearch(query, enabled, R.string.chat_models_filter) { query = it }
            LazyColumn(Modifier.weight(1f, fill = false).then(if (hyper) Modifier.overScrollVertical() else Modifier),
                state = list, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (community != null) item(key = -4) {
                    CatalogConnectionReview(community, protocol, appending, added)
                }
                if (!reviewing) item(key = -1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThetaFilterChip(hideAdded, { hideAdded = !hideAdded }, strings.get(R.string.model_remote_hide_added))
                        ThetaFilterChip(hideNonChat, { hideNonChat = !hideNonChat }, strings.get(R.string.model_remote_hide_non_chat))
                    }
                }
                if (!reviewing && protocols.size > 1) item(key = -5) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThetaFilterChip(filter == null, { filter = null },
                            strings.get(R.string.community_all_protocols, results.size), enabled = enabled)
                        protocols.forEach { value ->
                            ThetaFilterChip(filter == value, { filter = value },
                                strings.get(R.string.community_protocol_count, catalogProtocol(value), counts[value] ?: 0),
                                enabled = enabled)
                        }
                    }
                }
                item(key = -2) {
                    Text(strings.get(R.string.model_directory_remaining, visible.size, remaining),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item(key = -3) {
                    ModelBatchActions(selectable, selected, reviewing, enabled, candidates.capacity, { reviewing = it }, ::select)
                }
                if (visible.isEmpty()) item { Text(strings.get(R.string.model_remote_empty), Modifier.padding(16.dp)) }
                items(visible, key = { it }) { id ->
                    val source = remember(id) { MutableInteractionSource() }
                    val checked = id in selected || id in added
                    val canToggle = enabled && id !in added && (checked || remaining > 0)
                    val hyper = LocalThetaThemeTokens.current.hyper
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .hyperPressScale(canToggle, source)
                        .toggleable(checked, interactionSource = source, indication = if (hyper) null else LocalIndication.current,
                            enabled = canToggle, role = Role.Checkbox, onValueChange = { select(if (it) selected + id else selected - id) })
                        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThetaCheckbox(checked, null, enabled = canToggle)
                        val route = community?.details?.get(id)?.takeUnless { appending }
                        val effective = route?.protocolOverride ?: protocol
                        val target = route?.baseUrlOverride ?: endpoint
                        LlmBrandBadge(resolveModelBrand(id, providerName = providerName, baseUrl = target, protocol = effective), size = 24.dp)
                        Column(Modifier.weight(1f)) {
                            val name = discovered[id]?.displayName?.takeIf { it != id && validProfileDisplayName(it) }
                            Text(name ?: id, style = MaterialTheme.typography.bodyMedium)
                            if (name != null) Text(id, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val details = community?.details?.get(id)
                            val autoWindow = remember(id, discovered) { resolveAutoContextWindow(id, discovered[id]) }
                            val hasReasoning = details?.reasoning ?: remember(id, discovered, effective) {
                                !discovered[id]?.reasoningLevels.isNullOrEmpty() ||
                                    io.github.bytejuno.thetacore.chat.defaultReasoningLevelsForProtocol(effective, id, null).isNotEmpty()
                            }
                            val metaLabel = when {
                                id in added && autoWindow != null -> strings.get(R.string.model_directory_added_context, formatContextWindowShort(autoWindow))
                                id in added -> strings.get(R.string.model_directory_added)
                                autoWindow != null -> strings.get(R.string.batch_d_context_window, formatContextWindowShort(autoWindow))
                                else -> null
                            }
                            if (metaLabel != null || hasReasoning) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (metaLabel != null) {
                                        Text(
                                            metaLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (hasReasoning) {
                                        Text(
                                            strings.get(R.string.model_remote_reasoning_badge),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                            if (details != null) CatalogModelReview(details, discovered.getValue(id))
                            if (route?.protocolOverride != null || route?.baseUrlOverride != null) {
                                ModelRouteLabel(effective, target)
                            }
                        }
                    }
                }
            }
            if (onAddWithReasoning != null) {
                ThetaDivider()
                val summaryText = if (selectedReasoningLevels.isEmpty()) {
                    strings.get(R.string.model_remote_reasoning_auto)
                } else {
                    strings.get(R.string.model_remote_reasoning_selected, selectedReasoningLevels.size)
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        strings.get(R.string.model_remote_reasoning_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    ThetaTextButton(
                        onClick = { reasoningExpanded = !reasoningExpanded },
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(summaryText, style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.width(4.dp))
                        ThetaExpandChevron(reasoningExpanded)
                    }
                }
                ThetaExpandable(reasoningExpanded, spacing = 6.dp) {
                    ReasoningEffortMultiSelectChips(
                        options = protocolLevels,
                        selected = selectedReasoningLevels,
                        enabled = enabled,
                        showAutoChip = true,
                        autoSelected = selectedReasoningLevels.isEmpty(),
                        onSelectAuto = { selectedReasoningLevels = emptyList() },
                        onToggleLevel = { level ->
                            selectedReasoningLevels = toggleReasoningLevelSelection(selectedReasoningLevels, level)
                        },
                    )
                    Text(
                        strings.get(R.string.model_remote_reasoning_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            ThetaPrimaryButton(
                enabled = enabled && chosen.isNotEmpty(),
                onClick = {
                    val levels = selectedReasoningLevels.filter { it in protocolLevels }.takeIf { it.isNotEmpty() }
                    if (onAddWithReasoning != null) onAddWithReasoning(chosen, levels) else add(chosen)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(strings.get(R.string.model_remote_add_count, chosen.size))
            }
        }
    }
}
