package io.github.bytejuno.thetacore.subagent

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.serialization.json.JsonObject

@Composable
internal fun ForkReviewCard(review: ForkReview?, answer: (JsonObject?) -> Unit) {
    val strings = uiStrings()
    var visible by remember(review) { mutableStateOf(false) }
    fun cancel() {
        visible = false
        answer(null)
    }
    if (review == null) Text(strings.get(R.string.fork_expired))
    ThetaActionGroup {
        ThetaTextButton(onClick = { visible = true }, enabled = review != null) {
            Text(strings.get(R.string.fork_review))
        }
        ThetaTextButton(onClick = ::cancel) { Text(strings.get(R.string.fork_cancel)) }
    }
    if (!visible || review == null) return
    var selected by remember(review) { mutableStateOf(emptySet<Int>()) }
    var selectedOnly by remember(review) { mutableStateOf(false) }
    val filteredIndices = remember(selectedOnly, selected) { if (selectedOnly) selected.sorted() else null }
    val historyState = rememberLazyListState()
    ThetaDialog(title = strings.get(R.string.fork_review), onDismissRequest = ::cancel, wide = true,
        confirmLabel = if (selected.isEmpty()) strings.get(R.string.fork_skip)
            else strings.get(R.string.fork_share, selected.size),
        onConfirm = {
            visible = false
            answer(review.confirm(selected))
        }, dismissLabel = strings.get(R.string.fork_cancel)) {
        Text(strings.get(R.string.fork_share_size, review.recipients.size, review.selectedCharacters(selected)),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (selected.isNotEmpty() && selected.size < review.turns.size) {
            ThetaTextButton(onClick = { selectedOnly = !selectedOnly }) {
                Text(strings.get(if (selectedOnly) R.string.fork_show_history else R.string.fork_selected_only))
            }
        }
        // Start each review at the top without losing the position in the full history.
        val listState = if (selectedOnly) rememberLazyListState() else historyState
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(strings.get(R.string.fork_help), style = MaterialTheme.typography.bodySmall) }
            review.recipients.forEach { (number, task) ->
                item { Text(strings.get(R.string.fork_recipient, number, task), style = MaterialTheme.typography.bodyMedium) }
            }
            if (!selectedOnly && review.turns.isNotEmpty()) item {
                val all = selected.size == review.turns.size
                ThetaTextButton(onClick = { selected = if (all) emptySet() else review.turns.indices.toSet() }) {
                    Text(strings.get(if (all) R.string.fork_clear else R.string.fork_all))
                }
            }
            items(filteredIndices?.size ?: review.turns.size, key = { filteredIndices?.get(it) ?: it }) { position ->
                val index = filteredIndices?.get(position) ?: position
                val (prompt, reply) = review.turns[index]
                val checked = index in selected
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox) {
                    selected = if (it) selected + index else selected - index
                    if (selected.isEmpty()) selectedOnly = false
                }, verticalAlignment = Alignment.CenterVertically) {
                    ThetaCheckbox(checked, null)
                    Text(strings.get(R.string.fork_turn, index + 1), style = MaterialTheme.typography.titleSmall)
                }
                Text(prompt, color = MaterialTheme.colorScheme.primary)
                Text(reply, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
