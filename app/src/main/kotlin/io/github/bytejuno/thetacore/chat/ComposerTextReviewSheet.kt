package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.DocumentLimits
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ComposerTextReviewSheet(draft: ChatComposerDraft, canEdit: () -> Boolean) {
    val review = draft.review ?: return
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val close = { draft.dismissReview(review) }
    val current = review.current(draft)
    val available = current && canEdit()
    val over = review.text.length > COMPOSER_TEXT_LIMIT
    val full = draft.documents.size >= DocumentLimits.PER_MESSAGE
    fun apply(asDocument: Boolean) {
        if (canEdit()) draft.applyReview(review, asDocument)
    }
    key(review) {
        ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ThetaSheetHeader(strings.get(R.string.composer_review_title), close,
                    navigationLabel = strings.get(R.string.cancel))
                Text(strings.get(R.string.composer_review_hint), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
                ThetaTextField(review.text, review::change, modifier = Modifier.fillMaxWidth(), readOnly = !current,
                    minLines = 3, maxLines = 7, isError = review.rejected)
                if (!current || review.rejected || full) Text(when {
                    !current -> strings.get(R.string.composer_review_changed)
                    review.rejected -> strings.get(R.string.composer_review_split, DocumentLimits.CHARACTERS)
                    else -> strings.get(R.string.document_limit)
                }, style = MaterialTheme.typography.bodySmall, color = colors.error)
                if (!review.rejected) Text(strings.get(R.string.composer_review_count, review.text.length, COMPOSER_TEXT_LIMIT),
                    style = MaterialTheme.typography.labelMedium, color = if (over) colors.error else colors.onSurfaceVariant)
                ThetaPrimaryButton(onClick = { apply(false) }, enabled = available && review.canApplyTo(draft, false),
                    modifier = Modifier.fillMaxWidth()) { Text(strings.get(R.string.composer_review_replace)) }
                ThetaSecondaryButton(onClick = { apply(true) }, enabled = available && review.canApplyTo(draft, true),
                    modifier = Modifier.fillMaxWidth()) {
                    ThetaActionLabel(strings.get(R.string.composer_review_attach), R.drawable.ic_chat_attach)
                }
            }
        }
    }
}
