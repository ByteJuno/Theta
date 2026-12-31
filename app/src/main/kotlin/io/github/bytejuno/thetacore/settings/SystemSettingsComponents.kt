package io.github.bytejuno.thetacore.settings

import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.graphics.luminance
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.OpenWithOtherApp
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun SystemSettingsButton(label: String, onClick: () -> Unit) {
    val hyper = LocalThetaThemeTokens.current.hyper
    ThetaSecondaryButton(onClick = onClick) {
        Text(label, Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(8.dp))
        if (hyper) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.OpenWithOtherApp),
                contentDescription = uiStrings().get(R.string.system_settings_external),
                modifier = Modifier.size(18.dp),
            )
        } else {
            Icon(painterResource(R.drawable.ic_settings_open_external),
                uiStrings().get(R.string.system_settings_external), Modifier.size(18.dp))
        }
    }
}

/** Let long titles wrap without moving the status to a different horizontal anchor. */
@Composable
internal fun PermissionStatusHeading(title: String, state: String, ready: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Box(Modifier.widthIn(max = 120.dp)) { SettingsStatusBadge(state, ready) }
    }
}

/** Wrapping technical output with an optional, labelled inline copy action. */
@Composable
internal fun SettingsCodeBlock(text: String, copyLabel: String? = null, onCopy: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val background = if (isDark) colors.surfaceContainerLowest else colors.surfaceContainerLow
    val content: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionContainer(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = ThetaMonospace,
                    color = colors.onSurface, softWrap = true)
            }
            if (onCopy != null && copyLabel != null) {
                ThetaTextButton(onClick = onCopy, modifier = Modifier.widthIn(max = 112.dp)) {
                    if (tokens.hyper) {
                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Copy), null, Modifier.size(16.dp))
                    } else {
                        Icon(thetaIconPainter(R.drawable.ic_chat_copy), null, Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(copyLabel, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(
                Modifier.fillMaxWidth()
                    .squircleSurface(color = background, cornerRadius = thetaCorner(Corner.CONTROL))
                    .squircleBorder(0.5.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.18f else 0.24f), cornerRadius = thetaCorner(Corner.CONTROL)),
            ) { content() }
        }
    } else Surface(Modifier.fillMaxWidth(), color = background, shape = thetaShape(Corner.CONTROL), content = content)
}
