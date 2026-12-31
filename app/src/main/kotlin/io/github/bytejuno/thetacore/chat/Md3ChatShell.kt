package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaAccessoryButton
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.LlmBrandBadge
import io.github.bytejuno.thetacore.provider.resolveModelBrand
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
    val colors = MaterialTheme.colorScheme
    val activeRef = snapshot.models.catalog.bindings.activeChatModelRef
    val model = snapshot.models.catalog.availableChatModel()
    val modelLabel = snapshot.remote?.label ?: model?.label ?: strings.get(if (snapshot.models.loading) R.string.chat_models_loading else R.string.chat_profile_unconfigured)
    val roleTitle = snapshot.remote?.state?.title?.takeIf { it.isNotBlank() } ?: chatTopBarRoleTitle(snapshot, strings.get(R.string.app_name))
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
        val modelEnabled = snapshot.remote != null || (!snapshot.models.loading && !snapshot.models.saving && !snapshot.persona.busy)
        val source = remember { MutableInteractionSource() }
        Surface(onClick = openModel, enabled = modelEnabled, interactionSource = source,
            color = colors.surfaceContainerHigh, shape = CircleShape,
            modifier = Modifier.weight(1f).thetaPress(modelEnabled, source)) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = roleTitle,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (snapshot.remote == null && model != null) LlmBrandBadge(resolveModelBrand(snapshot.models.catalog, activeRef), size = 12.dp, framed = false)
                        Text(
                            text = modelLabel,
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(thetaIconPainter(R.drawable.ic_chat_chevron_down), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
            }
        }
        ChatTopBarActions(snapshot, actions)
    }
}

internal fun chatShellSessionEnabled(snapshot: ChatUiSnapshot): Boolean =
    !snapshot.chat.loading && !snapshot.models.saving && !snapshot.persona.busy
