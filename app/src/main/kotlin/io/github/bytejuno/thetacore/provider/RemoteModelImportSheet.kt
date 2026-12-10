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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.*
import top.yukonga.miuix.kmp.utils.overScrollVertical

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RemoteModelImportSheet(ids: List<String>, added: Set<String>, protocol: String, providerName: String,
    endpoint: String, enabled: Boolean, close: () -> Unit, add: (List<String>) -> Unit) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    var query by remember { mutableStateOf(String()) }
    var hideAdded by remember { mutableStateOf(true) }
    var hideNonChat by remember { mutableStateOf(true) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    val visible = remember(ids, added, query, hideAdded, hideNonChat) {
        ids.distinct().filter { it.contains(query.trim(), true) && (!hideAdded || it !in added) &&
            (!hideNonChat || !isLikelyNonChatModelId(it)) }
    }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = if (hyper) 0.dp else 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(strings.get(R.string.model_remote_title), style = MaterialTheme.typography.titleLarge)
            ThetaTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(strings.get(R.string.chat_models_filter)) },
                leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null) },
                trailingIcon = if (query.isNotEmpty()) { { IconButton(onClick = { query = String() }, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear))
                } } } else null)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThetaFilterChip(hideAdded, { hideAdded = !hideAdded }, strings.get(R.string.model_remote_hide_added))
                ThetaFilterChip(hideNonChat, { hideNonChat = !hideNonChat }, strings.get(R.string.model_remote_hide_non_chat))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = enabled, onClick = { selected = selected + visible.filterNot { it in added } }) { Text(strings.get(R.string.model_remote_select_all)) }
                TextButton(enabled = enabled, onClick = { selected = selected - visible.toSet() }) { Text(strings.get(R.string.model_remote_deselect_all)) }
            }
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(min = 48.dp).then(if (hyper) Modifier.overScrollVertical() else Modifier)) {
                if (visible.isEmpty()) item { Text(strings.get(R.string.model_remote_empty), Modifier.padding(16.dp)) }
                items(visible, key = { it }) { id ->
                    val source = remember(id) { MutableInteractionSource() }
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).hyperPressScale(enabled && id !in added, source)
                        .toggleable(id in selected || id in added, interactionSource = source, indication = if (hyper) null else LocalIndication.current,
                        enabled = enabled && id !in added, role = Role.Checkbox, onValueChange = { checked ->
                            selected = if (checked) selected + id else selected - id
                        }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThetaCheckbox(id in selected || id in added, null, enabled = enabled && id !in added)
                        LlmBrandBadge(resolveModelBrand(id, providerName = providerName, baseUrl = endpoint, protocol = protocol), size = 24.dp)
                        Text(id, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            ThetaTonalButton(enabled = enabled && selected.isNotEmpty(), onClick = { add(ids.distinct().filter { it in selected && it !in added }) }, modifier = Modifier.fillMaxWidth()) {
                Text(strings.get(R.string.model_remote_add_count, selected.size))
            }
        }
    }
}
