package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalEnableBlur
import io.github.bytejuno.thetacore.ui.theme.LocalGlassPageBackdrop
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaBarBackdropOverhang
import io.github.bytejuno.thetacore.ui.theme.ThetaProgressiveBottomBarBackdrop
import io.github.bytejuno.thetacore.ui.theme.ThetaProgressiveTopBarBackdrop
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.captureThetaBackdrop
import io.github.bytejuno.thetacore.ui.theme.rememberThetaGlassBackdrop
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaGlassPanel
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun MiuixChatShell(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    autoStartVoiceToken: Int = 0,
    drawerDismissToken: Int = 0,
) {
    val strings = uiStrings()
    val density = LocalDensity.current
    val tokens = LocalThetaThemeTokens.current
    val enableBlur = LocalEnableBlur.current
    val stageBackdrop = rememberThetaGlassBackdrop(tokens.canvas)
    // The blur draws above the measured composer and would repaint the navigation pills.
    val blurOverhang = if (stageBackdrop != null) ThetaBarBackdropOverhang else 0.dp
    var topHeight by remember { mutableIntStateOf(0) }
    var bottomHeight by remember { mutableIntStateOf(0) }
    ChatNavigationHost(snapshot, actions, drawerDismissToken = drawerDismissToken) { openDrawer, sidebarDockedOpen, openModel, trail ->
        Surface(color = tokens.canvas, modifier = Modifier.fillMaxSize()
            .semantics { contentDescription = strings.get(R.string.chat_shell_miuix) }) {
            CompositionLocalProvider(LocalGlassPageBackdrop provides stageBackdrop) {
                ChatWindowLayout(horizontalPadding = false) { compact ->
                    Box(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxSize()) {
                            ChatReadingFlow(snapshot, actions, trail = trail,
                                listModifier = Modifier.captureThetaBackdrop(stageBackdrop),
                                chromePadding = PaddingValues(top = with(density) { topHeight.toDp() },
                                    bottom = with(density) { bottomHeight.toDp() } + blurOverhang, start = ChatReadingInset, end = ChatReadingInset),
                                compact = compact)
                        }
                        ThetaProgressiveTopBarBackdrop(
                            backdrop = stageBackdrop,
                            backgroundColor = tokens.canvas,
                            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                                .onSizeChanged { topHeight = it.height }
                                .semantics { contentDescription = strings.get(R.string.chat_shell_glass_top) },
                        ) {
                            Column(Modifier.fillMaxWidth().background(tokens.canvas.copy(alpha = 0.96f)).chatHeaderInsets()) {
                                MiuixChatTopBar(snapshot, actions, openDrawer, openModel, backdrop = stageBackdrop, sidebarDockedOpen = sidebarDockedOpen)
                                if (snapshot.remote == null) LocalMemoryNoticeContent.current()
                            }
                        }
                        Column(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                .onSizeChanged { bottomHeight = it.height },
                        ) {
                            if (snapshot.remote == null) io.github.bytejuno.thetacore.browser.BrowserChatStage(
                                currentSessionId = snapshot.chat.sessionId,
                                isTurnActive = snapshot.chat.active,
                                isAssistantStreamingText = snapshot.chat.draft.isNotEmpty(),
                                modifier = Modifier.padding(horizontal = ChatComposerInset, vertical = ChatChromeGap),
                            )
                            ThetaProgressiveBottomBarBackdrop(
                                backdrop = stageBackdrop,
                                backgroundColor = tokens.canvas,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                // The glass layer extends above its measured top edge. Draw the goal
                                // and the composer together so it cannot cover the bottom of the goal.
                                Column(Modifier.fillMaxWidth()) {
                                    if (snapshot.remote == null) ChatGoalStrip(snapshot.chat, actions)
                                    else snapshot.remote.accessories()
                                    Box(
                                        Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = ReadingColumnWidth)
                                            .navigationBarsPadding().padding(horizontal = ChatComposerInset, vertical = ChatChromeGap)
                                            .semantics { contentDescription = strings.get(R.string.chat_shell_glass_bottom) },
                                    ) {
                                        MiuixComposerCabin(compact, snapshot, actions, autoStartVoiceToken, openModel, glass = enableBlur, backdrop = stageBackdrop)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MiuixComposerCabin(
    compact: Boolean,
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    autoStartVoiceToken: Int = 0,
    openModel: (() -> Unit)? = null,
    glass: Boolean = false,
    layered: Boolean = true,
    backdrop: Backdrop? = null,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val dockCorner = thetaCorner(Corner.DOCK)
    val shape = remember(dockCorner) { GlassShape(dockCorner) }
    val resolvedBackdrop = backdrop ?: LocalGlassPageBackdrop.current
    val fallback = Modifier
        .squircleSurface(
            color = if (glass) tokens.composerContainer.copy(alpha = 0.96f) else tokens.composerContainer,
            cornerRadius = dockCorner,
        )
        .squircleBorder(0.5.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.22f else 0.16f), cornerRadius = dockCorner)
    WithSafeSquircle {
        Box(
            modifier = Modifier.fillMaxWidth().then(
                if (glass) Modifier.thetaGlassPanel(backdrop = resolvedBackdrop, shape = shape, isDark = isDark, fallback = fallback)
                else fallback,
            ),
        ) {
            ChatComposerContent(compact, snapshot, actions, autoStartVoiceToken, layered, openModel)
        }
    }
}
