package io.github.bytejuno.thetacore.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings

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
    val canvas = if (tokens.hyper && !isDark) colors.surfaceContainerLow else colors.surface
    val scroll = rememberScrollState()
    var titleHeight by remember { mutableIntStateOf(1) }
    val collapse = if (tokens.hyper) (scroll.value.toFloat() / titleHeight).coerceIn(0f, 1f) else 1f
    BackHandler { if (canGoBack) onBack() }
    Surface(Modifier.fillMaxSize(), color = canvas) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 12.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(enabled = canGoBack, onClick = onBack) {
                    Icon(painterResource(R.drawable.ic_settings_back), uiStrings().get(R.string.settings_back))
                }
                Text(title, Modifier.weight(1f).padding(vertical = 8.dp).alpha(collapse)
                    .then(if (collapse < .5f) Modifier.clearAndSetSemantics {} else Modifier),
                    style = MaterialTheme.typography.titleLarge)
                headerAction()
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)
                    .navigationBarsPadding()
                    .padding(horizontal = tokens.pageInset, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(tokens.contentGap),
            ) {
                if (tokens.hyper) {
                    Text(title, Modifier.fillMaxWidth().onSizeChanged { titleHeight = it.height.coerceAtLeast(1) }
                        .alpha(1f - collapse).then(if (collapse >= .5f) Modifier.clearAndSetSemantics {} else Modifier)
                        .padding(top = 4.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.headlineMedium, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                }
                content()
                actions()
            }
        }
    }
}
