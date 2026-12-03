package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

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
    onDismiss: () -> Unit,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(turns, query) { filterConversationTurns(turns, query) }

    ThetaPageWindow { ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = if (tokens.hyper) tokens.canvas else colors.surface,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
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
                FilterChip(
                    selected = qaOnly,
                    onClick = onToggleQaOnly,
                    label = { Text(strings.get(R.string.chat_nav_qa_only), style = MaterialTheme.typography.labelMedium) },
                )
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(strings.get(R.string.chat_nav_search_hint), style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = {
                    Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        TextButton(onClick = { query = "" }) {
                            Text(strings.get(R.string.chat_nav_clear_search), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                },
                singleLine = true,
                shape = CircleShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = if (tokens.hyper) tokens.composerContainer else colors.surfaceContainerHigh,
                    unfocusedContainerColor = if (tokens.hyper) tokens.composerContainer else colors.surfaceContainerHigh,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                ),
            )

            if (hasOlder) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    TextButton(enabled = !loadingOlder, onClick = onLoadOlder) {
                        if (loadingOlder) {
                            CircularProgressIndicator(Modifier.size(14.dp).padding(end = 6.dp), strokeWidth = 2.dp)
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
                    Modifier.fillMaxWidth().heightIn(max = 420.dp),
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
    } }
}

@Composable
private fun OutlineTurnRow(turn: ConversationTurnSummary, onClick: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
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
        Box(
            Modifier
                .fillMaxWidth()
                .squircleSurface(color = tokens.composerContainer, cornerRadius = 16.dp)
                .clickable(role = SemanticsRole.Button, onClick = onClick),
        ) { content() }
    } else {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(14.dp),
            color = colors.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth(),
        ) { content() }
    }
}
