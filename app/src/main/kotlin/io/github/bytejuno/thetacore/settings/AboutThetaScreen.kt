package io.github.bytejuno.thetacore.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.BuildConfig
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaBrandMark
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

private fun revision(strings: UiStrings) = BuildConfig.THETA_REVISION.take(8)
    .ifBlank { strings.get(R.string.theta_build_unknown) }

internal fun thetaBuildSummary(strings: UiStrings) = strings.get(
    R.string.theta_build_summary, BuildConfig.VERSION_NAME, revision(strings),
)

@Composable
internal fun AboutThetaScreen(back: () -> Unit) {
    val strings = uiStrings()
    val context = LocalContext.current
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val title = strings.get(R.string.theta_about)
    val rows = listOf(
        Triple(R.string.theta_build_code, BuildConfig.VERSION_CODE.toString(), true),
        Triple(R.string.theta_build_type, BuildConfig.BUILD_TYPE, false),
        Triple(R.string.theta_build_revision, revision(strings), true),
        Triple(R.string.theta_build_time, BuildConfig.THETA_BUILD_EPOCH.takeIf { it > 0L }
            ?.let { strings.dateTime(it * 1000L) }.orEmpty().ifBlank { strings.get(R.string.theta_build_unknown) }, false),
    )
    SettingsPage(title, back) {
        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (tokens.hyper) {
                val dockCorner = thetaCorner(Corner.DOCK)
                WithSafeSquircle {
                    Box(
                        Modifier.size(84.dp)
                            .squircleSurface(color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest, cornerRadius = dockCorner)
                            .squircleBorder(0.5.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.16f else 0.12f), cornerRadius = dockCorner),
                        contentAlignment = Alignment.Center,
                    ) {
                        ThetaBrandMark(Modifier.size(60.dp))
                    }
                }
            } else {
                ThetaBrandMark(Modifier.size(72.dp))
            }
            Text(strings.get(R.string.app_name), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            if (tokens.hyper) {
                WithSafeSquircle {
                    Box(
                        Modifier.squircleSurface(color = colors.surfaceContainerHigh, cornerRadius = thetaCorner(Corner.TAG))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    ) {
                        Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.labelMedium,
                            fontFamily = ThetaMonospace, color = colors.onSurfaceVariant)
                    }
                }
            } else {
                Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurfaceVariant)
            }
        }
        SettingsSectionTitle(strings.get(R.string.theta_build_info))
        SettingsItemGroup(rows.size) { index ->
            val (label, value, mono) = rows[index]
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(
                    value,
                    Modifier.weight(1.4f),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = if (mono) ThetaMonospace else null,
                    textAlign = TextAlign.End,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        SettingsCard {
            SettingsLink(
                title = strings.get(R.string.theta_build_copy),
                summary = null,
                icon = if (tokens.hyper) null else R.drawable.ic_chat_copy,
                leadingContent = if (tokens.hyper) {
                    {
                        WithSafeSquircle {
                            Box(
                                Modifier.padding(end = 4.dp).size(28.dp).squircleSurface(
                                    color = colors.primary.copy(alpha = if (isDark) 0.20f else 0.13f),
                                    cornerRadius = thetaCorner(Corner.TAG),
                                ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(rememberSymbolPainter(MiuixIcons.Symbol.Copy), null, Modifier.size(18.dp), tint = colors.primary)
                            }
                        }
                    }
                } else null,
            ) {
                val info = buildString {
                    appendLine(strings.get(R.string.app_name))
                    appendLine(BuildConfig.VERSION_NAME)
                    rows.forEach { (label, value, _) -> appendLine(strings.get(R.string.theta_build_pair, strings.get(label), value)) }
                }
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(title, info))
            }
        }
    }
}
