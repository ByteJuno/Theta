package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaCircularProgress
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.BorderStroke
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.HistoryMatch
import io.github.bytejuno.thetacore.agent.run.HistoryMatches
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.utils.overScrollVertical

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatOutlineSheet(
    turns: List<ConversationTurnSummary>,
    qaOnly: Boolean,
    hasOlder: Boolean,
    loadingOlder: Boolean,
    onToggleQaOnly: () -> Unit,
    onLoadOlder: () -> Unit,
    onSelectTurn: (ConversationTurnSummary) -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    session: String?,
    revision: Long,
    search: (suspend (String, Long, String) -> HistoryMatches)?,
    read: (suspend (HistoryMatch) -> ChatState)?,
    onMatch: (HistoryMatch, ChatState) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val tokens = LocalThetaThemeTokens.current
    val needle = query.trim()

    ThetaBottomSheet(
        onDismissRequest = onDismiss,
        skipPartiallyExpanded = true,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = if (tokens.hyper) 0.dp else 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    strings.get(R.string.chat_nav_outline_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                ThetaFilterChip(
                    selected = qaOnly,
                    onClick = onToggleQaOnly,
                    label = strings.get(R.string.chat_nav_qa_only),
                )
            }

            ThetaTextField(
                value = query,
                onValueChange = { if (it.length <= 512) onQuery(it) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(strings.get(R.string.chat_nav_search_hint), style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = {
                    Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        TextButton(onClick = { onQuery(String()) }) {
                            Text(strings.get(R.string.chat_nav_clear_search), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                },
                singleLine = true,
                shape = if (tokens.hyper) RoundedCornerShape(16.dp) else CircleShape,
                containerColor = if (tokens.hyper && !isDark) colors.surfaceContainerLow else null,
            )

            if (needle.isNotEmpty() && session != null && search != null && read != null) {
                key(session, revision, needle) {
                    ConversationMatches(session, revision, needle, search, read, onMatch)
                }
                return@Column
            }
            val filtered = remember(turns, query) { filterConversationTurns(turns, query) }
            if (hasOlder) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    TextButton(enabled = !loadingOlder, onClick = onLoadOlder) {
                        if (loadingOlder) {
                            ThetaCircularProgress(size = 14.dp, strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            strings.get(if (loadingOlder) R.string.chat_nav_loading_older else R.string.chat_nav_load_older_search),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                    Text(
                        strings.get(R.string.chat_nav_no_matches),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 420.dp).then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filtered, key = { it.absoluteIndex }) { turn ->
                        OutlineTurnRow(
                            turn = turn,
                            onClick = {
                                onSelectTurn(turn)
                                onDismiss()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OutlineTurnRow(turn: ConversationTurnSummary, onClick: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val tokens = LocalThetaThemeTokens.current
    val content: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Surface(
                shape = CircleShape,
                color = colors.primary.copy(alpha = 0.12f),
                modifier = Modifier.padding(top = 2.dp),
            ) {
                Text(
                    strings.get(R.string.chat_nav_turn_number, turn.turnNumber),
                    Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    turn.userPreview.ifBlank { strings.get(R.string.chat_nav_turn_images) },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (turn.assistantPreview.isNotBlank()) {
                    Text(
                        turn.assistantPreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (turn.toolCount > 0 || turn.hasImages) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (turn.toolCount > 0) {
                            Text(
                                strings.get(R.string.chat_nav_turn_tools, turn.toolCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.primary,
                            )
                        }
                        if (turn.hasImages) {
                            Text(
                                strings.get(R.string.chat_nav_turn_images),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
    if (tokens.hyper) {
        val source = remember { MutableInteractionSource() }
        WithSafeSquircle {
            Box(
                Modifier
                    .fillMaxWidth()
                    .hyperPressScale(true, source)
                    .squircleSurface(color = tokens.composerContainer, cornerRadius = 16.dp)
                    .clickable(role = SemanticsRole.Button, interactionSource = source, indication = null, onClick = onClick),
            ) { content() }
        }
    } else {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(14.dp),
            color = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest,
            border = BorderStroke(0.7.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.38f else 0.5f)),
            modifier = Modifier.fillMaxWidth(),
        ) { content() }
    }
}
