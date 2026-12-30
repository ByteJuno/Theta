package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.*
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConfiguredModelRows(models: List<EnabledModel>, catalog: ProviderCatalog, providerId: String?,
    protocol: String, providerName: String, endpoint: String, noAuth: Boolean, enabled: Boolean,
    edit: (String) -> Unit, change: (List<EnabledModel>) -> Unit) {
    val strings = uiStrings()
    if (models.isEmpty()) return
    val hyper = LocalThetaThemeTokens.current.hyper
    val large = models.size > 8
    var query by remember(providerId) { mutableStateOf(String()) }
    var open by remember(providerId) { mutableStateOf(false) }
    var batch by remember(providerId) { mutableStateOf(false) }
    var reviewing by remember(providerId) { mutableStateOf(false) }
    var selected by remember(providerId) { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    val defaults = remember(providerId, catalog.bindings) {
        listOfNotNull(catalog.bindings.activeChatModelRef, catalog.bindings.activeImageModelRef)
            .filter { it.providerId == providerId }.mapTo(mutableSetOf()) { it.modelId }
    }
    fun select(next: Set<String>) {
        selected = next
        if (next.isEmpty()) reviewing = false
    }
    fun close() {
        open = false
        batch = false
        select(emptySet())
    }
    @Composable fun row(model: EnabledModel, picking: Boolean) {
        ConfiguredModelRow(model, catalog, providerId, protocol, providerName, endpoint, noAuth, enabled, picking, selected) {
            val id = model.modelId
            if (picking) select(if (id in selected) selected - id else selected + id)
            else { close(); edit(id) }
        }
    }
    val results = remember(models, query, providerName) { models.modelResults(query) { rank(it.modelId, it.alias, providerName) } }
    if (large) {
        SettingsCard {
            SettingsLink(strings.get(R.string.model_directory_manage, models.size), strings.get(R.string.model_directory_hint),
                enabled = enabled) { open = true }
        }
        models.filter { it.modelId in defaults }.forEach { row(it, false) }
    } else {
        if (models.size >= 4 || query.isNotBlank()) DirectorySearch(query, enabled) { query = it }
        ThetaFilterChip(false, { open = true; batch = true }, strings.get(R.string.model_batch_select), enabled = enabled)
        if (results.isEmpty()) Text(strings.get(R.string.model_remote_empty))
        results.forEach { row(it, false) }
    }
    if (!open) return
    val visible = if (reviewing) models.filter { it.modelId in selected } else results
    val list = rememberLazyListState()
    val removeTitle = strings.get(R.string.model_directory_remove, selected.size)
    LaunchedEffect(query, reviewing) { list.scrollToItem(0) }
    ThetaBottomSheet(onDismissRequest = ::close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.model_directory_manage, visible.size), style = MaterialTheme.typography.titleLarge)
                ThetaFilterChip(batch, { batch = !batch; select(emptySet()) }, strings.get(R.string.model_batch_select), enabled = enabled)
            }
            if (!reviewing) DirectorySearch(query, enabled) { query = it }
            LazyColumn(Modifier.weight(1f, fill = false).then(if (hyper) Modifier.overScrollVertical() else Modifier),
                state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (batch) item(key = -1) {
                    ModelBatchActions(visible.mapTo(linkedSetOf()) { it.modelId }, selected, reviewing, enabled,
                        review = { reviewing = it }, change = ::select)
                }
                if (visible.isEmpty()) item { Text(strings.get(R.string.model_remote_empty), Modifier.padding(16.dp)) }
                items(visible, key = { it.modelId }) { row(it, batch) }
            }
            if (batch) ThetaTextButton(onClick = { confirm = true }, enabled = enabled && selected.isNotEmpty(),
                contentColor = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(removeTitle)
            }
        }
    }
    if (confirm) {
        val hidden = selected.size - visible.count { it.modelId in selected }
        val message = buildList {
            if (hidden > 0) add(strings.get(R.string.model_directory_hidden, hidden))
            if (selected.size == models.size) add(strings.get(R.string.model_directory_remove_all))
            else add(strings.get(if (selected.any { it in defaults }) R.string.model_directory_remove_default
                else R.string.model_directory_remove_body))
        }.joinToString(System.lineSeparator())
        ThetaConfirmDialog(title = removeTitle, message = message,
            confirmLabel = strings.get(R.string.model_delete_selected), dismissLabel = strings.get(R.string.cancel),
            destructive = true, confirmEnabled = enabled, onDismiss = { confirm = false }, onConfirm = {
                val remaining = models.filterNot { it.modelId in selected }
                confirm = false
                close()
                query = String()
                change(remaining)
            })
    }
}

@Composable
private fun ConfiguredModelRow(model: EnabledModel, catalog: ProviderCatalog, providerId: String?,
    protocol: String, providerName: String, endpoint: String, noAuth: Boolean, enabled: Boolean,
    batch: Boolean, selected: Set<String>, click: () -> Unit) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val ref = providerId?.let { ModelRef(it, model.modelId) }
    val source = remember(model.modelId) { MutableInteractionSource() }
    SettingsCard(modifier = Modifier.hyperPressScale(enabled, source)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .then(if (batch) Modifier.semantics { this.selected = model.modelId in selected } else Modifier)
            .clickable(enabled = enabled, role = if (batch) Role.Checkbox else Role.Button,
                interactionSource = source, indication = if (hyper) null else LocalIndication.current) {
            click()
        }.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (batch) ThetaCheckbox(model.modelId in selected, null, enabled = enabled)
            else LlmBrandBadge(resolveModelBrand(model.modelId, model.label, providerName, model.baseUrlOverride ?: endpoint, model.protocolOverride ?: protocol, noAuth), size = 30.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(model.label, style = MaterialTheme.typography.titleSmall)
                if (model.protocolOverride != null || model.baseUrlOverride != null) {
                    ModelRouteLabel(model.protocolOverride ?: protocol, model.baseUrlOverride ?: endpoint)
                }
                if (model.alias != null) Text(model.modelId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (model.contextWindow ?: inferKnownContextWindow(model.modelId))?.let {
                        SettingsStatusBadge(formatContextWindowShort(it), positive = false)
                    }
                    model.parameters.reasoningLevel?.let { SettingsStatusBadge(strings.get(R.string.model_reasoning_badge, it), positive = false) }
                    if (model.chat) SettingsStatusBadge(strings.get(R.string.providers_badge_chat), positive = false)
                    if (model.image) SettingsStatusBadge(strings.get(R.string.providers_badge_image), positive = false)
                    if (ref != null && ref == catalog.bindings.activeChatModelRef) SettingsStatusBadge(strings.get(R.string.providers_badge_default_chat), positive = true)
                    if (ref != null && ref == catalog.bindings.activeImageModelRef) SettingsStatusBadge(strings.get(R.string.providers_badge_default_image), positive = true)
                }
            }
        }
    }
}
