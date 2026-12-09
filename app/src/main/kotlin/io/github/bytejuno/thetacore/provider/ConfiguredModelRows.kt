package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.clickable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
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
    val hyper = LocalThetaThemeTokens.current.hyper
    var query by remember { mutableStateOf(String()) }
    var batch by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    if (models.size >= 4) ThetaTextField(query, { query = it }, enabled = enabled, singleLine = true,
        modifier = Modifier.fillMaxWidth(), placeholder = { Text(strings.get(R.string.model_search_placeholder)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null) })
    if (models.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThetaFilterChip(batch, { batch = !batch; selected = emptySet() }, strings.get(R.string.model_batch_select), enabled = enabled)
        if (batch) TextButton(enabled = enabled && selected.isNotEmpty(), onClick = {
            change(models.filterNot { it.modelId in selected }); selected = emptySet()
        }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), modifier = Modifier.heightIn(min = 48.dp)) {
            Text(strings.get(R.string.model_delete_selected))
        }
    }
    models.filter { models.size < 4 || it.label.contains(query.trim(), true) || it.modelId.contains(query.trim(), true) }.forEach { model ->
        val ref = providerId?.let { ModelRef(it, model.modelId) }
        val source = remember(model.modelId) { MutableInteractionSource() }
        SettingsCard {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).hyperPressScale(enabled, source)
                .then(if (batch) Modifier.semantics { this.selected = model.modelId in selected } else Modifier)
                .clickable(enabled = enabled, role = if (batch) Role.Checkbox else Role.Button,
                    interactionSource = source, indication = if (hyper) null else LocalIndication.current) {
                if (batch) selected = if (model.modelId in selected) selected - model.modelId else selected + model.modelId
                else edit(model.modelId)
            }.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (batch) ThetaCheckbox(model.modelId in selected, null, enabled = enabled)
                else LlmBrandBadge(resolveModelBrand(model.modelId, model.label, providerName, endpoint, protocol, noAuth), size = 30.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(model.label, style = MaterialTheme.typography.titleSmall)
                    if (model.alias != null) Text(model.modelId, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        model.contextWindow?.let { SettingsStatusBadge(formatContextWindowShort(it), positive = true) }
                        model.parameters.reasoningLevel?.let { SettingsStatusBadge(strings.get(R.string.model_reasoning_badge, it), positive = true) }
                        if (model.chat) SettingsStatusBadge(strings.get(R.string.providers_badge_chat), positive = true)
                        if (model.image) SettingsStatusBadge(strings.get(R.string.providers_badge_image), positive = true)
                        if (ref != null && ref == catalog.bindings.activeChatModelRef) SettingsStatusBadge(strings.get(R.string.providers_badge_default_chat), positive = true)
                        if (ref != null && ref == catalog.bindings.activeImageModelRef) SettingsStatusBadge(strings.get(R.string.providers_badge_default_image), positive = true)
                    }
                }
            }
        }
    }
}
