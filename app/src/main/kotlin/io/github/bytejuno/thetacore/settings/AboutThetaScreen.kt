package io.github.bytejuno.thetacore.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.BuildConfig
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.uiStrings

private fun revision(strings: UiStrings) = BuildConfig.THETA_REVISION.take(8)
    .ifBlank { strings.get(R.string.theta_build_unknown) }

internal fun thetaBuildSummary(strings: UiStrings) = strings.get(
    R.string.theta_build_summary, BuildConfig.VERSION_NAME, revision(strings),
)

@Composable
internal fun AboutThetaScreen(back: () -> Unit) {
    val strings = uiStrings()
    val context = LocalContext.current
    val title = strings.get(R.string.theta_about)
    val rows = listOf(
        R.string.theta_build_code to BuildConfig.VERSION_CODE.toString(),
        R.string.theta_build_type to BuildConfig.BUILD_TYPE,
        R.string.theta_build_revision to revision(strings),
        R.string.theta_build_time to BuildConfig.THETA_BUILD_EPOCH.takeIf { it > 0L }
            ?.let { strings.dateTime(it * 1000L) }.orEmpty().ifBlank { strings.get(R.string.theta_build_unknown) },
    )
    SettingsPage(title, back) {
        Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(painterResource(R.drawable.ic_theta_mark), null, Modifier.size(72.dp))
            Text(strings.get(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SettingsSectionTitle(strings.get(R.string.theta_build_info))
        SettingsItemGroup(rows.size) { index ->
            val (label, value) = rows[index]
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(value, Modifier.weight(1.4f), style = MaterialTheme.typography.bodyMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SettingsCard {
            SettingsLink(strings.get(R.string.theta_build_copy), null, R.drawable.ic_chat_copy) {
                val info = buildString {
                    appendLine(strings.get(R.string.app_name))
                    appendLine(BuildConfig.VERSION_NAME)
                    rows.forEach { (label, value) -> appendLine(strings.get(R.string.theta_build_pair, strings.get(label), value)) }
                }
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(title, info))
            }
        }
    }
}
