package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalGlassPageBackdrop
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaGlassPanel
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal fun AddAction(label: Int, enabled: Boolean, onClick: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    if (tokens.hyper) {
        GlassIconButton(
            onClick = { if (enabled) onClick() },
            backdrop = LocalGlassPageBackdrop.current,
            modifier = if (!enabled) Modifier.semantics { disabled() } else Modifier,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Add),
                contentDescription = uiStrings().get(label),
                modifier = Modifier.size(24.dp),
                tint = colors.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
            )
        }
        return
    }
    ThetaIconButton(onClick = onClick, enabled = enabled) {
        Icon(painterResource(R.drawable.ic_chat_new), uiStrings().get(label))
    }
}

/** Tactile liquid-glass text pill action for Hyper mode; ThetaTextButton for Material 3. */
@Composable
internal fun SettingsHeaderTextAction(
    label: String,
    enabled: Boolean = true,
    emphasized: Boolean = false,
    onClick: () -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    if (!tokens.hyper) {
        ThetaTextButton(onClick = onClick, enabled = enabled) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    val isDark = colors.surface.luminance() < 0.5f
    val source = remember { MutableInteractionSource() }
    val corner = thetaCorner(Corner.DOCK)
    val shape = remember(corner) { GlassShape(corner) }
    val fallback = Modifier
        .squircleSurface(
            color = if (isDark) colors.surfaceContainerHigh.copy(alpha = 0.85f) else colors.surfaceContainerLowest.copy(alpha = 0.92f),
            cornerRadius = corner,
        )
        .squircleBorder(
            0.5.dp,
            colors.outlineVariant.copy(alpha = if (isDark) 0.22f else 0.16f),
            cornerRadius = corner,
        )
    WithSafeSquircle {
        Box(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .hyperPressScale(enabled, source)
                .thetaGlassPanel(
                    backdrop = LocalGlassPageBackdrop.current,
                    shape = shape,
                    isDark = isDark,
                    fallback = fallback,
                )
                .semantics { if (!enabled) disabled() }
                .clickable(
                    interactionSource = source,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = when {
                    !enabled -> colors.disabledContentColor
                    emphasized -> colors.primary
                    else -> colors.onSurface
                },
            )
        }
    }
}

@Composable
internal fun SettingsRefreshAction(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    SettingsHeaderIconAction(MiuixIcons.Symbol.Refresh, R.drawable.ic_chat_refresh, label, enabled, onClick)
}

/** Glass circular icon action for Hyper mode; ThetaIconButton for Material 3. */
@Composable
internal fun SettingsHeaderIconAction(
    symbol: VariableSymbol,
    fallbackDrawable: Int,
    description: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    if (tokens.hyper) {
        GlassIconButton(
            onClick = { if (enabled) onClick() },
            backdrop = LocalGlassPageBackdrop.current,
            modifier = if (!enabled) Modifier.semantics { disabled() } else Modifier,
        ) {
            Icon(
                painter = rememberSymbolPainter(symbol),
                contentDescription = description,
                modifier = Modifier.size(24.dp),
                tint = if (enabled) colors.onSurface else colors.disabledContentColor,
            )
        }
        return
    }
    ThetaIconButton(onClick = onClick, enabled = enabled) {
        Icon(painterResource(fallbackDrawable), description, Modifier.size(22.dp))
    }
}

/** Delegates to the unified [ThetaSearchField] primitive so corner/icon/semantics stay consistent. */
@Composable
internal fun SettingsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    clearDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClear: (() -> Unit)? = null,
) {
    ThetaSearchField(
        query = query,
        onQueryChange = onQueryChange,
        placeholder = placeholder,
        modifier = modifier,
        enabled = enabled,
        onClear = { onClear?.invoke() ?: onQueryChange(String()) },
    )
}

internal class ItemAction(val label: Int, val enabled: Boolean, val run: () -> Unit)

@Composable
internal fun ItemMenu(description: String, actions: List<ItemAction>, inTopBar: Boolean = false) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    var expanded by remember { mutableStateOf(false) }
    Box {
        if (hyper && inTopBar) {
            GlassIconButton(
                onClick = { expanded = true },
                backdrop = LocalGlassPageBackdrop.current,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                    contentDescription = description,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        } else {
            ThetaIconButton(onClick = { expanded = true }) {
                if (hyper) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                        contentDescription = description,
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Icon(painterResource(R.drawable.ic_session_more), description, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        ThetaDropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            actions.forEach { action ->
                ThetaMenuItem(text = { Text(strings.get(action.label)) }, enabled = action.enabled, onClick = {
                    expanded = false
                    action.run()
                })
            }
        }
    }
}
