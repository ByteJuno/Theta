package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun MiuixChatShell(snapshot: ChatUiSnapshot, actions: ChatUiActions, autoStartVoiceToken: Int = 0) {
    val strings = uiStrings()
    val hazeState = rememberHazeState()
    val density = LocalDensity.current
    val tokens = LocalThetaThemeTokens.current
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    ChatNavigationHost(snapshot, actions) { openDrawer, openModel ->
        Surface(color = tokens.canvas, modifier = Modifier.fillMaxSize()
            .semantics { contentDescription = strings.get(R.string.chat_shell_miuix) }) {
            ChatWindowLayout(horizontalPadding = false) { compact ->
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        ChatReadingFlow(snapshot, actions,
                            listModifier = Modifier.hazeSource(hazeState),
                            chromePadding = PaddingValues(top = with(density) { topHeight.toDp() },
                                bottom = with(density) { bottomHeight.toDp() }, start = ChatGutter, end = ChatGutter))
                    }
                    Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().onSizeChanged { topHeight = it.height }
                        .chatHazeEffect(hazeState, tokens.canvas, topFade = true)
                        .statusBarsPadding()
                        .semantics { contentDescription = strings.get(R.string.chat_shell_glass_top) }) {
                        MiuixChatTopBar(snapshot, chatShellSessionEnabled(snapshot), openDrawer, openModel, actions.newSession) {
                            if (compact || snapshot.chat.active || snapshot.chat.pending) ChatComposerMode(snapshot.approval.mode, actions.approvalSettings)
                        }
                        LocalMemoryNoticeContent.current()
                    }
                    WithSafeSquircle {
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomHeight = it.height }
                            .chatHazeEffect(hazeState, tokens.canvas)
                            .background(Brush.verticalGradient(listOf(tokens.canvas.copy(alpha = 0f),
                                tokens.canvas.copy(alpha = 0.94f), tokens.canvas.copy(alpha = 0.98f))))) {
                            Box(Modifier.align(Alignment.BottomCenter).widthIn(max = ChatPageWidth)
                                .navigationBarsPadding().padding(horizontal = ChatGutter, vertical = if (compact) 4.dp else 8.dp)
                                .squircleClip(cornerRadius = 24.dp)
                                .semantics { contentDescription = strings.get(R.string.chat_shell_glass_bottom) }) {
                                MiuixComposerCabin(compact, snapshot, actions, autoStartVoiceToken, openModel, glass = true)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MiuixComposerCabin(compact: Boolean, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    autoStartVoiceToken: Int = 0, openModel: (() -> Unit)? = null, glass: Boolean = false, layered: Boolean = true) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    WithSafeSquircle {
        Box(Modifier.fillMaxWidth().squircleSurface(
            color = if (glass) tokens.composerContainer.copy(alpha = 0.98f) else tokens.composerContainer, cornerRadius = 24.dp)
            .squircleBorder(0.5.dp, colors.outlineVariant.copy(alpha = 0.25f), cornerRadius = 24.dp)) {
            ChatComposerContent(compact, snapshot, actions, autoStartVoiceToken, layered, openModel)
        }
    }
}
