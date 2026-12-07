package io.github.bytejuno.thetacore.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.utils.overScrollVertical

/** One full-height scroll owner; actions stay reachable with an IME, landscape or large text. */
@Composable
internal fun SettingsPage(
    title: String,
    onBack: () -> Unit,
    canGoBack: Boolean = true,
    headerAction: @Composable () -> Unit = {},
    actions: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val canvas = colors.surface
    val scroll = rememberScrollState()
    var titleHeight by remember { mutableIntStateOf(1) }
    val collapse = if (tokens.hyper) (scroll.value.toFloat() / titleHeight).coerceIn(0f, 1f) else 1f
    val mdScrolled = if (!tokens.hyper) (scroll.value / 24f).coerceIn(0f, 1f) else 0f
    val topBarColor = if (tokens.hyper) canvas else lerp(canvas, colors.surfaceContainer, mdScrolled * 0.65f)
    val dividerAlpha = if (tokens.hyper) {
        (if (isDark) 0.36f else 0.22f) * collapse
    } else {
        (if (isDark) 0.38f else 0.42f) * mdScrolled
    }
    BackHandler(enabled = io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive.current) { if (canGoBack) onBack() }
    Surface(Modifier.fillMaxSize(), color = canvas) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Column(Modifier.fillMaxWidth().background(topBarColor)) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 12.dp, top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val backSource = remember { MutableInteractionSource() }
                    IconButton(
                        enabled = canGoBack,
                        onClick = onBack,
                        interactionSource = backSource,
                        modifier = Modifier.hyperPressScale(canGoBack, backSource),
                    ) {
                        Icon(painterResource(R.drawable.ic_settings_back), uiStrings().get(R.string.settings_back))
                    }
                    Text(
                        title,
                        Modifier.weight(1f).padding(vertical = 8.dp).alpha(collapse)
                            .then(if (collapse < .5f) Modifier.clearAndSetSemantics {} else Modifier),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = if (tokens.hyper) FontWeight.SemiBold else MaterialTheme.typography.titleLarge.fontWeight,
                    )
                    headerAction()
                }
                if (dividerAlpha > 0.01f) {
                    HorizontalDivider(thickness = 0.5.dp, color = colors.outlineVariant.copy(alpha = dividerAlpha))
                }
            }
            Column(
                Modifier.weight(1f).fillMaxWidth()
                    .then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier)
                    .verticalScroll(scroll)
                    .navigationBarsPadding()
                    .padding(horizontal = if (tokens.hyper) 12.dp else tokens.pageInset, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(tokens.contentGap),
            ) {
                if (tokens.hyper) {
                    Text(
                        title,
                        Modifier.fillMaxWidth().onSizeChanged { titleHeight = it.height.coerceAtLeast(1) }
                            .graphicsLayer {
                                alpha = 1f - collapse
                                translationY = -collapse * 12.dp.toPx()
                            }
                            .then(if (collapse >= .5f) Modifier.clearAndSetSemantics {} else Modifier)
                            .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
                        style = MaterialTheme.typography.headlineMedium,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Normal,
                    )
                }
                content()
                actions()
            }
        }
    }
}
