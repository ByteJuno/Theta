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
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.serialization.json.JsonObject

@Composable
internal fun ForgetReviewCard(review: ForgetReview?, answer: (JsonObject?) -> Unit) {
    val strings = uiStrings()
    var visible by remember(review) { mutableStateOf(false) }
    var preferences by remember(review) { mutableStateOf(false) }
    fun cancel() {
        visible = false
        answer(null)
    }
    Text(strings.get(if (review == null) R.string.focus_error else R.string.focus_chat_review),
        style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThetaTextButton(onClick = { visible = true }, enabled = review != null) {
            Text(strings.get(R.string.focus_forget_preview))
        }
        ThetaTextButton(onClick = ::cancel) { Text(strings.get(R.string.memory_cancel)) }
    }
    if (visible && review != null) {
        val preview = review.preview(preferences)
        ThetaDialog(title = strings.get(R.string.focus_forget_related), onDismissRequest = ::cancel,
            confirmLabel = strings.get(R.string.focus_chat_remove), confirmEnabled = preview.hasMatches,
            onConfirm = {
                visible = false
                answer(review.confirm(preferences))
            }, dismissLabel = strings.get(R.string.memory_cancel), onDismiss = ::cancel, destructive = true, wide = true) {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(preview.memory.query, style = MaterialTheme.typography.titleMedium)
                SettingsSwitchRow(strings.get(R.string.focus_forget_preferences), preferences, { preferences = it })
                ForgetMatches(preview)
            }
        }
    }
}
