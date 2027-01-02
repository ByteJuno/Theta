package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaAccessoryButton
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Md3ChatShell(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    autoStartVoiceToken: Int = 0,
    drawerDismissToken: Int = 0,
) {
    val strings = uiStrings()
    ChatNavigationHost(snapshot, actions, drawerDismissToken = drawerDismissToken) { openDrawer, sidebarDockedOpen, openModel, trail ->
        Surface(color = LocalThetaThemeTokens.current.canvas, modifier = Modifier.fillMaxSize()
            .semantics { contentDescription = strings.get(R.string.chat_shell_md3) }) {
            ChatWindowLayout(horizontalPadding = false) { compact ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().chatHeaderInsets()) {
                        Md3ChatTopBar(snapshot, actions, openDrawer, openModel, sidebarDockedOpen = sidebarDockedOpen)
                    }
                }
                if (snapshot.remote == null) LocalMemoryNoticeContent.current()
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    ChatReadingFlow(snapshot, actions, trail = trail, chromePadding = PaddingValues(horizontal = ChatReadingInset), compact = compact)
                    if (snapshot.remote == null) io.github.bytejuno.thetacore.browser.BrowserChatStage(
                        currentSessionId = snapshot.chat.sessionId,
                        isTurnActive = snapshot.chat.active,
                        isAssistantStreamingText = snapshot.chat.draft.isNotEmpty(),
                        modifier = Modifier.padding(horizontal = ChatComposerInset, vertical = ChatChromeGap),
                    )
                    if (snapshot.remote == null) ChatGoalStrip(snapshot.chat, actions)
                    else snapshot.remote.accessories()
                    Md3ComposerIsland(compact, snapshot, actions, autoStartVoiceToken, openModel,
                        Modifier.navigationBarsPadding().padding(horizontal = ChatComposerInset, vertical = ChatChromeGap))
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
    Row(Modifier.chatHeaderRow().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            ThetaAccessoryButton(onClick = openDrawer) {
                Icon(
                    thetaIconPainter(R.drawable.ic_chat_menu),
                    strings.get(if (sidebarDockedOpen) R.string.chat_collapse_drawer else R.string.chat_open_drawer),
                    Modifier.size(20.dp),
                )
            }
            if (!sidebarDockedOpen && snapshot.remote == null) BackgroundChatBadge(snapshot.chat)
        }
        ChatHeaderTitle(snapshot, actions, openModel, Modifier.weight(1f))
        ChatTopBarActions(snapshot, actions)
    }
}

internal fun chatShellSessionEnabled(snapshot: ChatUiSnapshot): Boolean =
    !snapshot.chat.loading && !snapshot.models.saving && !snapshot.persona.busy
