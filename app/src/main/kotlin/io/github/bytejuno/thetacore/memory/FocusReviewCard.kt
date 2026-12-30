package io.github.bytejuno.thetacore.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.serialization.json.JsonObject

@Composable
internal fun FocusReviewCard(review: FocusReview?, answer: (JsonObject?) -> Unit) {
    val strings = uiStrings()
    var visible by remember(review) { mutableStateOf(false) }
    fun cancel() {
        visible = false
        answer(null)
    }
    if (review == null) Text(strings.get(R.string.focus_error))
    ThetaActionGroup {
        ThetaTextButton(onClick = { visible = true }, enabled = review != null) {
            Text(strings.get(R.string.focus_review))
        }
        ThetaTextButton(onClick = ::cancel) { Text(strings.get(R.string.memory_cancel)) }
    }
    if (!visible || review == null) return
    val change = review.change
    fun section(policy: BriefPolicy): String =
        (if (change.updatesTopics) policy.topics.joinToString(BRIEF_LINE) else policy.preference)
            .ifBlank { strings.get(R.string.focus_empty_section) }
    ThetaDialog(title = strings.get(if (change.updatesTopics) R.string.focus_edit_topics else R.string.focus_preference),
        onDismissRequest = ::cancel, confirmLabel = strings.get(R.string.focus_accept), onConfirm = {
            visible = false
            answer(review.confirm())
        }, dismissLabel = strings.get(R.string.memory_cancel), onDismiss = ::cancel, wide = true) {
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (change.pausesUpdates) Text(strings.get(R.string.focus_last_topic_help))
            if (change.sendsTopics) Text(strings.get(R.string.focus_edit_web))
            if (change.usesModel) Text(strings.get(R.string.focus_model_hint))
            if (change.updatesTopics) Text(strings.get(R.string.focus_preserve_history))
            Text(strings.get(R.string.focus_before), style = MaterialTheme.typography.labelLarge)
            Text(section(change.before))
            Text(strings.get(R.string.focus_after), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
            Text(section(change.after))
        }
    }
}
