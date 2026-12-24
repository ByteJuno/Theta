package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.chatHazeEffect
import io.github.bytejuno.thetacore.ui.theme.LocalEnableBlur
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

internal val LocalMiuixHazeState = staticCompositionLocalOf<HazeState?> { null }

@Composable
internal fun MiuixSettingsPage(
    title: String, onBack: () -> Unit, canGoBack: Boolean,
    headerAction: @Composable () -> Unit, actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    MiuixSettingsShell(title, onBack, canGoBack, headerAction = headerAction) {
        val hazeState = LocalMiuixHazeState.current
        Column(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical().verticalScroll(scroll)) {
            Column(
                Modifier.fillMaxWidth()
                    .then(if (hazeState != null) Modifier.hazeSource(hazeState) else Modifier)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                content()
                actions()
            }
        }
    }
}

/** Native app bar owns both title layouts and the nested-scroll collapse state. */
@Composable
internal fun MiuixSettingsShell(
    title: String,
    onBack: () -> Unit,
    canGoBack: Boolean = true,
    backDescription: String = uiStrings().get(R.string.settings_back),
    subtitle: String? = null,
    headerAction: @Composable () -> Unit = {},
    headerContent: @Composable () -> Unit = {},
    applySystemBarInsets: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val collapsed by remember(scrollBehavior) {
        derivedStateOf { scrollBehavior.state.collapsedFraction >= 0.5f }
    }
    val largeTitlePlaceholder = 0x200B.toChar().toString()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val enableBlur = LocalEnableBlur.current
    val hazeState = rememberHazeState()
    WithSafeSquircle {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding().nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = tokens.canvas,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(
                    modifier = Modifier.chatHazeEffect(hazeState, tokens.canvas, topFade = true),
                    title = if (collapsed) title else "",
                    largeTitle = if (collapsed) largeTitlePlaceholder else title,
                    subtitle = subtitle.orEmpty(),
                    color = Color.Transparent,
                    titleColor = colors.onSurface,
                    largeTitleColor = colors.onSurface,
                    subtitleColor = colors.onSurfaceVariant,
                    scrollBehavior = scrollBehavior,
                    defaultWindowInsetsPadding = applySystemBarInsets,
                    navigationIcon = {
                        ThetaIconButton(onClick = onBack, enabled = canGoBack) {
                            Icon(painterResource(R.drawable.ic_settings_back), backDescription,
                                tint = if (canGoBack) colors.onSurface else colors.disabledContentColor)
                        }
                    },
                    actions = { headerAction() },
                    bottomContent = headerContent,
                )
            },
        ) { padding ->
            CompositionLocalProvider(LocalMiuixHazeState provides if (enableBlur) hazeState else null) {
                Column(
                    Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                        .then(if (applySystemBarInsets) Modifier.navigationBarsPadding() else Modifier),
                    content = content,
                )
            }
        }
    }
}
