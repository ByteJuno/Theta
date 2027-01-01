package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.markdown.chatStepStyle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.uiStrings

/** Host, plugin and remote operations share one disclosure. Long payloads belong in its body. */
@Composable
internal fun ToolDisclosureRow(
    title: String,
    state: Int,
    expanded: Boolean,
    argPreview: String? = null,
    elapsed: String? = null,
    fraction: Float? = null,
    succeeded: Boolean = state == R.string.chat_tool_complete,
    quiet: Boolean = false,
    reason: String? = null,
    onToggle: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val running = state == R.string.chat_tool_running
    val issue = state == R.string.chat_tool_failed || state == R.string.chat_tool_rejected ||
        state == R.string.chat_tool_unknown
    val status = strings.get(state)
    val tint = when {
        issue && !quiet -> colors.error
        running -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val source = remember { MutableInteractionSource() }
    val onExpand = LocalOnChatItemExpand.current
    val hyper = LocalThetaThemeTokens.current.hyper
    val label = when {
        fraction != null -> strings.get(R.string.timeline_task_progress, title, (fraction * 100).toInt())
        argPreview != null -> formatTimelineToolTitle(title, argPreview)
        succeeded || issue -> title
        else -> strings.get(R.string.chat_tool_capsule, title, status)
    }
    Row(
        Modifier.fillMaxWidth().thetaPress(true, source)
            .semantics { stateDescription = status }
            .clickable(role = Role.Button, onClickLabel = strings.get(if (expanded) R.string.chat_collapse else R.string.chat_tool_details),
                interactionSource = source, indication = if (hyper) null else ripple()) {
                if (!expanded) onExpand()
                onToggle()
            }
            .heightIn(min = TimelineRowHeight).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(buildAnnotatedString {
            append(label)
            val start = label.indexOf(title)
            if (start >= 0) addStyle(SpanStyle(color = if (running) colors.primary else colors.onSurface,
                fontWeight = FontWeight.SemiBold), start, start + title.length)
        }, Modifier.weight(if (reason == null) 1f else .8f), style = MaterialTheme.typography.bodyMedium.chatStepStyle(),
            color = colors.onSurfaceVariant, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        if (reason != null) Text(reason, Modifier.weight(1.65f), style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        if (issue || (argPreview != null && fraction == null && !succeeded)) {
            // Give both the name and the status room even at large font scales.
            val space = if (issue) Modifier.weight(if (reason == null) 1.2f else 1.55f) else Modifier.widthIn(max = 128.dp)
            Text(status, space, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End,
                color = tint, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        if (elapsed != null && !issue) Text(elapsed, style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (issue && !expanded) Text(strings.get(R.string.chat_tool_details), Modifier.widthIn(max = 68.dp),
            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1,
            softWrap = false, overflow = TextOverflow.Ellipsis)
        ThetaExpandChevron(expanded, Modifier.padding(end = 4.dp).size(13.dp))
    }
}
