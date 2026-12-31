package io.github.bytejuno.thetacore.settings

import io.github.bytejuno.thetacore.ui.theme.ThetaAccessoryButton
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun Md3SettingsPage(
    title: String, onBack: () -> Unit, canGoBack: Boolean,
    headerAction: @Composable () -> Unit, actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    Md3SettingsShell(title, onBack, scroll, canGoBack, headerAction = headerAction) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll)
                .padding(settingsPagePadding()),
            verticalArrangement = Arrangement.spacedBy(SettingsGroupSpacing),
        ) {
            content()
            actions()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Md3SettingsShell(
    title: String,
    onBack: () -> Unit,
    scroll: ScrollState,
    canGoBack: Boolean = true,
    backDescription: String = uiStrings().get(R.string.settings_back),
    subtitle: String? = null,
    headerAction: @Composable () -> Unit = {},
    headerContent: @Composable () -> Unit = {},
    applySystemBarInsets: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val windowSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    var bodyWidthPx by remember(windowSize) { mutableIntStateOf(windowSize.width) }
    val sidePadding = with(density) { settingsHorizontalCenterPadding(bodyWidthPx.toDp()) }
    val bodySafeInsets = rememberSettingsBodySafeInsets()
    val horizontalSafeInsets = rememberSettingsHorizontalSafeInsets()
    val topBarInsets = TopAppBarDefaults.windowInsets
        .union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
    Surface(Modifier.fillMaxSize(), color = colors.surface) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Surface(color = colors.surfaceContainerLow) {
                Column {
                    TopAppBar(
                        title = {
                            Column {
                                val useTwoLines = subtitle == null && density.fontScale >= 1.2f
                                Text(
                                    title, modifier = Modifier.semantics { heading() },
                                    style = if (useTwoLines) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                                    maxLines = if (useTwoLines) 2 else 1, overflow = TextOverflow.Ellipsis,
                                )
                                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            }
                        },
                        navigationIcon = {
                            ThetaAccessoryButton(onClick = onBack, enabled = canGoBack) {
                                Icon(
                                    painterResource(R.drawable.ic_settings_back),
                                    backDescription,
                                    tint = if (canGoBack) colors.onSecondaryContainer else colors.onSurfaceVariant,
                                )
                            }
                        },
                        actions = { headerAction() },
                        windowInsets = if (applySystemBarInsets) topBarInsets else WindowInsets(0, 0, 0, 0),
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainerLow),
                    )
                    Box(
                        Modifier.fillMaxWidth()
                            .then(if (applySystemBarInsets) Modifier.windowInsetsPadding(horizontalSafeInsets) else Modifier),
                    ) {
                        headerContent()
                    }
                }
            }
            CompositionLocalProvider(LocalSettingsSidePadding provides sidePadding) {
                Column(
                    Modifier.weight(1f).fillMaxWidth()
                        .then(if (applySystemBarInsets) Modifier.windowInsetsPadding(bodySafeInsets) else Modifier)
                        .onSizeChanged { if (it.width != bodyWidthPx) bodyWidthPx = it.width },
                    content = content,
                )
            }
        }
    }
}
