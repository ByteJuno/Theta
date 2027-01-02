package io.github.bytejuno.thetacore.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.thetaPress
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
        ThetaSearchField(query, { query = it.take(96) }, strings.get(searchLabel), Modifier.padding(vertical = 8.dp))
    }
    key(term) {
        LazyColumn(Modifier.fillMaxWidth().selectableGroup().weight(1f, fill = false).heightIn(max = 420.dp)) {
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
internal fun ChatChoiceRow(
    name: String,
    selected: Boolean,
    enabled: Boolean,
    trailing: (@Composable () -> Unit)? = null,
    choose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hyper = LocalThetaThemeTokens.current.hyper
    val source = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().thetaPress(enabled, source)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, interactionSource = source,
            indication = if (hyper) null else ripple(), onClick = choose)
        .heightIn(min = 50.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!hyper) ThetaChoiceIndicator(selected, enabled = enabled)
        Text(name, Modifier.weight(1f), fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) colors.primary else colors.onSurface)
        trailing?.invoke()
        if (hyper) ThetaChoiceIndicator(selected, enabled = enabled)
    }
}
