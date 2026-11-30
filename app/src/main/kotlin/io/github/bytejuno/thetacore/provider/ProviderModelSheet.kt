package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens

internal enum class ModelPurpose(val title: Int) {
    CHAT(R.string.providers_chat_binding), IMAGE(R.string.providers_image_binding);

    fun active(catalog: ProviderCatalog) = when (this) {
        CHAT -> catalog.bindings.activeChatModelRef
        IMAGE -> catalog.bindings.activeImageModelRef
    }
}

internal data class ModelChoice(val ref: ModelRef, val label: String, val provider: String)

internal fun ProviderCatalog.choices(purpose: ModelPurpose, query: String): List<ModelChoice> {
    val search = query.trim()
    return providers.flatMap { (connection, models) ->
        models.filter { if (purpose == ModelPurpose.CHAT) it.chat else it.image }
            .filter { model -> listOf(connection.displayName, model.label, model.modelId).any { it.contains(search, ignoreCase = true) } }
            .map { ModelChoice(ModelRef(connection.providerId, it.modelId), it.label, connection.displayName) }
    }.sortedByDescending { it.ref == purpose.active(this) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProviderModelSheet(
    catalog: ProviderCatalog, purpose: ModelPurpose, enabled: Boolean, busy: Boolean, error: Int?,
    close: () -> Unit, select: (ModelRef?) -> Unit, manage: (() -> Unit)? = null, sessionWindow: Long? = null,
) {
    val strings = uiStrings()
    var query by rememberSaveable { mutableStateOf("") }
    val choices = remember(catalog, purpose, query) { catalog.choices(purpose, query) }
    val active = purpose.active(catalog)
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp)) {
            Text(strings.get(purpose.title), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp),
                singleLine = true, placeholder = { Text(strings.get(R.string.providers_search)) })
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
            LazyColumn(Modifier.weight(1f, fill = false)) {
                if (purpose == ModelPurpose.IMAGE && query.isBlank()) item {
                    ModelChoiceRow(strings.get(R.string.providers_image_none), null, active == null, enabled) { select(null) }
                }
                items(choices) { model ->
                    val selected = active == model.ref
                    val metadata = if (selected && sessionWindow != null)
                        strings.get(R.string.picker_provider_session_window, model.provider, sessionWindow)
                    else model.provider
                    ModelChoiceRow(model.label, metadata, selected, enabled) { select(model.ref) }
                }
                if (choices.isEmpty()) item { Text(strings.get(R.string.providers_no_matches), Modifier.padding(vertical = 16.dp)) }
            }
            if (manage != null) TextButton(enabled = !busy, onClick = manage) { Text(strings.get(R.string.chat_profile_manage)) }
        }
    }
}

@Composable
private fun ModelChoiceRow(label: String, provider: String?, selected: Boolean, enabled: Boolean, select: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
        .background(if (selected) colors.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = select)
        .heightIn(min = 48.dp).padding(horizontal = tokens.pageInset, vertical = tokens.smallGap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(tokens.smallGap)) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge,
                color = if (selected) colors.onSecondaryContainer else colors.onSurface)
            provider?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant) }
        }
        RadioButton(selected, onClick = null, enabled = enabled)
    }
}
