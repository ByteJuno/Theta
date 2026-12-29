package io.github.bytejuno.thetacore.settings

import android.content.Intent
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import io.github.bytejuno.thetacore.BuildConfig
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.update.ReleaseStatus
import io.github.bytejuno.thetacore.update.ThetaReleases
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun HostUpdateCard() {
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<ReleaseStatus?>(null) }
    val published = status as? ReleaseStatus.Published
    val summary = when (val result = status) {
        null -> strings.get(R.string.host_release_hint)
        ReleaseStatus.Empty -> strings.get(R.string.host_release_empty)
        ReleaseStatus.Unavailable -> strings.get(R.string.host_release_failed)
        ReleaseStatus.Limited -> strings.get(R.string.host_release_limited)
        is ReleaseStatus.Published -> strings.get(
            if (result.newer) R.string.host_release_found else R.string.host_release_current, result.tag)
    }
    SettingsItemGroup(if (published == null) 1 else 2) { index ->
        if (index == 0) {
            SettingsLink(strings.get(if (checking) R.string.host_release_checking else R.string.host_release_check),
                summary, enabled = !checking) {
                checking = true
                status = null
                scope.launch {
                    try {
                        status = withContext(Dispatchers.IO) { ThetaReleases().check(BuildConfig.VERSION_NAME) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        status = ReleaseStatus.Unavailable
                    } finally { checking = false }
                }
            }
        } else if (published != null) {
            SettingsLink(strings.get(R.string.host_release_open), published.tag) {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, published.page.toUri())) }
                    .onFailure { status = ReleaseStatus.Unavailable }
            }
        }
    }
}
