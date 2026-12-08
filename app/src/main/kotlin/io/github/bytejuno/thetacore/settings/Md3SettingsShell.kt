package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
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
            Modifier.fillMaxSize().verticalScroll(scroll).navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
            actions()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val topBarColor = lerp(colors.surface, colors.surfaceContainer, (scroll.value / 24f).coerceIn(0f, 1f) * .65f)
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        containerColor = colors.surface,
        topBar = {
            Surface(color = topBarColor) {
                Column {
                    TopAppBar(
                        title = {
                            Column {
                                Text(title, style = MaterialTheme.typography.titleLarge)
                                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = onBack, enabled = canGoBack) {
                                Icon(painterResource(R.drawable.ic_settings_back), backDescription)
                            }
                        },
                        actions = { headerAction() },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = topBarColor),
                    )
                    headerContent()
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), content = content)
    }
}
