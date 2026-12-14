package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun DirectorySearch(query: String, enabled: Boolean, placeholder: Int = R.string.model_search_placeholder,
    change: (String) -> Unit) {
    val strings = uiStrings()
    ThetaTextField(query, change, enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth(),
        placeholder = { Text(strings.get(placeholder)) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null) },
        trailingIcon = if (query.isEmpty()) null else { {
            IconButton(onClick = { change(String()) }, enabled = enabled, modifier = Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear))
            }
        } })
}

@Composable
internal fun ModelBatchActions(visible: Set<String>, selected: Set<String>, reviewing: Boolean, enabled: Boolean,
    capacity: Int = PROVIDER_MODEL_LIMIT, review: (Boolean) -> Unit, change: (Set<String>) -> Unit) {
    val strings = uiStrings()
    val missing = visible - selected
    val checked = missing.isEmpty() && visible.isNotEmpty()
    val fits = missing.size <= capacity - selected.size
    Column(Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            ThetaFilterChip(reviewing, { review(!reviewing) }, strings.get(R.string.model_directory_selected, selected.size),
                enabled = enabled && (reviewing || selected.isNotEmpty()))
            TextButton(enabled = enabled && visible.isNotEmpty() && fits,
                onClick = { change(if (checked) selected - visible else selected + visible) }) {
                Text(strings.get(when {
                    reviewing -> R.string.model_directory_clear
                    checked -> R.string.model_remote_deselect_all
                    else -> R.string.model_remote_select_all
                }))
            }
        }
        if (!fits) Text(strings.get(R.string.model_directory_refine),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
