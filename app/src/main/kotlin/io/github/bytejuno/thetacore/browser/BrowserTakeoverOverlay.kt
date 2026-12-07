package io.github.bytejuno.thetacore.browser

import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.browserAction
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.launch

/**
 * Foreground manual-takeover panel hosting the exact shared offscreen WebView so the user can
 * complete QR scans, logins, or interactive flows with persistent cookies & storage intact.
 */
@Composable
internal fun BrowserTakeoverOverlay(controller: SharedBrowserController) {
    val state by controller.state.collectAsState()
    if (!state.takeoverActive) return
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    BackHandler {
        scope.launch { controller.finishManualTakeover() }
    }
    Surface(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = strings.get(R.string.host_cap_browser_takeover_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = state.url.ifBlank { strings.get(R.string.host_cap_browser_idle_url) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    state.takeoverReason?.let { reason ->
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                ThetaPrimaryButton(onClick = { scope.launch { controller.finishManualTakeover() } }) {
                    Text(strings.get(R.string.host_cap_browser_takeover_done))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    enabled = state.canGoBack,
                    onClick = { scope.launch { runCatching { controller.navigateBack() } } },
                ) { Text(strings.get(R.string.host_cap_browser_back)) }
                TextButton(
                    enabled = state.canGoForward,
                    onClick = { scope.launch { runCatching { controller.navigateForward() } } },
                ) { Text(strings.get(R.string.host_cap_browser_forward)) }
                TextButton(
                    onClick = { scope.launch { runCatching { controller.reloadPage() } } },
                ) { Text(strings.get(R.string.host_cap_browser_reload)) }
            }
            HorizontalDivider()
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx ->
                    FrameLayout(ctx).also { container ->
                        controller.attachToContainer(container)
                    }
                },
                onRelease = { container ->
                    controller.detachFromContainer(container)
                },
            )
        }
    }
}
