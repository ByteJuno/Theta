package io.github.bytejuno.thetacore.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun <T> ColumnScope.ChatChoiceDirectory(
    choices: List<T>, id: (T) -> String, name: (T) -> String,
    @StringRes searchLabel: Int, @StringRes noMatchLabel: Int,
    shortcuts: (@Composable () -> Unit)? = null,
    row: @Composable (T) -> Unit,
) {
    val strings = uiStrings()
    var query by rememberSaveable { mutableStateOf(String()) }
    val term = query.trim()
    val matches = remember(choices, term, name) {
        if (term.isEmpty()) choices else choices.filter { name(it).contains(term, ignoreCase = true) }
    }
    if (choices.size > 5 || query.isNotEmpty()) {
        ThetaTextField(
            value = query, onValueChange = { query = it.take(96) },
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), singleLine = true,
            leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp)) },
            placeholder = { Text(strings.get(searchLabel)) },
            trailingIcon = if (query.isEmpty()) null else { {
                IconButton(onClick = { query = String() }) {
                    Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear), Modifier.size(18.dp))
                }
            } },
        )
    }
    key(term) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 420.dp)) {
            if (term.isEmpty() && shortcuts != null) item { shortcuts() }
            if (matches.isEmpty() && term.isNotEmpty()) item {
                Text(strings.get(noMatchLabel), Modifier.padding(vertical = 16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(matches, key = id) { choice -> row(choice) }
        }
    }
}

@Composable
internal fun ChatChoiceRow(name: String, selected: Boolean, enabled: Boolean, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val hyper = LocalThetaThemeTokens.current.hyper
    val source = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().hyperPressScale(enabled, source)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, interactionSource = source,
            indication = if (hyper) null else ripple(), onClick = choose)
        .heightIn(min = 50.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!hyper) ThetaChoiceIndicator(selected, enabled = enabled)
        Text(name, Modifier.weight(1f), fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.primary else colors.onSurface)
        if (hyper) ThetaChoiceIndicator(selected, enabled = enabled)
    }
}
