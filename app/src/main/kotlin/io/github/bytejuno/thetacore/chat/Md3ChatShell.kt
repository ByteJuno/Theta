package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.LlmBrandBadge
import io.github.bytejuno.thetacore.provider.resolveModelBrand
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Md3ChatShell(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    autoStartVoiceToken: Int = 0,
    drawerDismissToken: Int = 0,
) {
    val strings = uiStrings()
    ChatNavigationHost(snapshot, actions, drawerDismissToken = drawerDismissToken) { openDrawer, sidebarDockedOpen, openModel ->
        Surface(color = LocalThetaThemeTokens.current.canvas, modifier = Modifier.fillMaxSize()
            .semantics { contentDescription = strings.get(R.string.chat_shell_md3) }) {
            ChatWindowLayout(horizontalPadding = false) { compact ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                        Md3ChatTopBar(snapshot, actions, openDrawer, openModel, sidebarDockedOpen = sidebarDockedOpen)
                    }
                }
                LocalMemoryNoticeContent.current()
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    ChatReadingFlow(snapshot, actions, chromePadding = PaddingValues(horizontal = 16.dp), compact = compact)
                    io.github.bytejuno.thetacore.browser.BrowserChatStage(
                        currentSessionId = snapshot.chat.sessionId,
                        isTurnActive = snapshot.chat.active,
                        isAssistantStreamingText = snapshot.chat.draft.isNotEmpty(),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                    Md3ComposerIsland(compact, snapshot, actions, autoStartVoiceToken, openModel,
                        Modifier.navigationBarsPadding().padding(start = 14.dp, end = 14.dp, bottom = 8.dp))
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun Md3ChatTopBar(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    openDrawer: () -> Unit,
    openModel: () -> Unit,
    sidebarDockedOpen: Boolean = false,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val activeRef = snapshot.models.catalog.bindings.activeChatModelRef
    val model = snapshot.models.catalog.availableChatModel()
    val modelLabel = model?.label ?: strings.get(if (snapshot.models.loading) R.string.chat_models_loading else R.string.chat_profile_unconfigured)
    val otherRunning = !sidebarDockedOpen && snapshot.chat.activeSessionIds.any { it != snapshot.chat.sessionId }
    val sessionTitle = snapshot.chat.character?.card?.name ?: snapshot.chat.takeIf { it.messages.isNotEmpty() }?.let { chat ->
        chat.sessions.firstOrNull { it.sessionId == chat.sessionId }?.title?.takeIf { it.isNotBlank() }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            FilledTonalIconButton(onClick = openDrawer) {
                Icon(
                    painterResource(R.drawable.ic_chat_menu),
                    strings.get(if (sidebarDockedOpen) R.string.chat_collapse_drawer else R.string.chat_open_drawer),
                    Modifier.size(20.dp),
                )
            }
            if (otherRunning) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 4.dp, end = 4.dp)
                        .size(10.dp)
                        .background(colors.surfaceContainerLow, CircleShape)
                        .padding(1.5.dp)
                        .background(colors.primary, CircleShape),
                )
            }
        }
        Surface(onClick = openModel, enabled = !snapshot.models.loading && !snapshot.models.saving && !snapshot.persona.busy,
            color = colors.surfaceContainerHigh, shape = CircleShape, modifier = Modifier.weight(1f)) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Column(Modifier.weight(1f)) {
                    if (sessionTitle != null) {
                        Text(
                            text = sessionTitle,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (model != null) LlmBrandBadge(resolveModelBrand(snapshot.models.catalog, activeRef), size = 14.dp, framed = false)
                            Text(
                                text = modelLabel,
                                modifier = Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (model != null) LlmBrandBadge(resolveModelBrand(snapshot.models.catalog, activeRef), size = 18.dp, framed = false)
                            Text(modelLabel,
                                modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(snapshot.persona.label ?: strings.get(R.string.reading_default_assistant),
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
            }
        }
        if (snapshot.chat.hasReplyArchive || snapshot.chat.taskTrail.isNotEmpty()) {
            var trail by remember(snapshot.chat.sessionId) { mutableStateOf(false) }
            if (trail) TaskTrailSheet(snapshot.chat.taskTrail) { trail = false }
            var menu by remember(snapshot.chat.sessionId) { mutableStateOf(false) }
            var archive by remember(snapshot.chat.sessionId) { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(painterResource(R.drawable.ic_session_more), strings.get(R.string.chat_top_more_actions))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (snapshot.chat.taskTrail.isNotEmpty()) DropdownMenuItem(text = { Text(strings.get(R.string.task_history_title)) },
                        onClick = { menu = false; trail = true })
                    if (snapshot.chat.hasReplyArchive) DropdownMenuItem(text = { Text(strings.get(R.string.chat_reply_archive)) },
                        onClick = { menu = false; archive = true })
                }
            }
            if (archive) ReplyArchiveSheet(snapshot.chat, actions) { archive = false }
        }
        NewConversationButton(chatShellSessionEnabled(snapshot), strings.get(R.string.chat_new), onClick = actions.newSession)
    }
}

internal fun chatShellSessionEnabled(snapshot: ChatUiSnapshot): Boolean =
    !snapshot.chat.loading && !snapshot.models.saving && !snapshot.persona.busy
