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
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalEnableBlur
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
    val enableBlur = LocalEnableBlur.current
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    ChatNavigationHost(snapshot, actions) { openDrawer, openModel ->
        Surface(color = tokens.canvas, modifier = Modifier.fillMaxSize()
            .semantics { contentDescription = strings.get(R.string.chat_shell_miuix) }) {
            ChatWindowLayout(horizontalPadding = false) { compact ->
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        ChatReadingFlow(snapshot, actions,
                            listModifier = Modifier.then(if (enableBlur) Modifier.hazeSource(hazeState) else Modifier),
                            chromePadding = PaddingValues(top = with(density) { topHeight.toDp() },
                                bottom = with(density) { bottomHeight.toDp() }, start = 16.dp, end = 16.dp),
                            compact = compact)
                    }
                    Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().onSizeChanged { topHeight = it.height }
                        .chatHazeEffect(hazeState, tokens.canvas, topFade = true)
                        .statusBarsPadding()
                        .semantics { contentDescription = strings.get(R.string.chat_shell_glass_top) }) {
                        MiuixChatTopBar(snapshot, chatShellSessionEnabled(snapshot), openDrawer, openModel, actions.newSession)
                        LocalMemoryNoticeContent.current()
                    }
                    WithSafeSquircle {
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { bottomHeight = it.height }
                            .chatHazeEffect(hazeState, tokens.canvas)
                            .then(
                                if (enableBlur) {
                                    Modifier.background(Brush.verticalGradient(listOf(
                                        tokens.canvas.copy(alpha = 0f),
                                        tokens.canvas.copy(alpha = 0.94f),
                                        tokens.canvas.copy(alpha = 0.98f),
                                    )))
                                } else {
                                    Modifier.background(tokens.canvas)
                                },
                            )) {
                            Box(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)
                                .squircleClip(cornerRadius = thetaCorner(Corner.DOCK))
                                .semantics { contentDescription = strings.get(R.string.chat_shell_glass_bottom) }) {
                                MiuixComposerCabin(compact, snapshot, actions, autoStartVoiceToken, openModel, glass = enableBlur)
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
            color = if (glass) tokens.composerContainer.copy(alpha = 0.98f) else tokens.composerContainer, cornerRadius = thetaCorner(Corner.DOCK))
            .squircleBorder(0.5.dp, colors.outlineVariant.copy(alpha = 0.25f), cornerRadius = thetaCorner(Corner.DOCK))) {
            ChatComposerContent(compact, snapshot, actions, autoStartVoiceToken, layered, openModel)
        }
    }
}
