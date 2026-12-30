package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults as MiuixButtonDefaults
import top.yukonga.miuix.kmp.basic.DropdownDefaults as MiuixDropdownDefaults
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

private val TextButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

/** Compact secondary action. Use the foreground tint only for deliberate emphasis, e.g. stop. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ThetaTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = Color.Unspecified,
    contentPadding: PaddingValues = TextButtonPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val active = if (contentColor == Color.Unspecified) colors.onSurface else contentColor
    val surface = active.copy(alpha = if (active == colors.onSurface) 0.065f else 0.10f)
    val inactive = colors.onSurface.copy(alpha = 0.04f)
    if (!tokens.hyper) {
        FilledTonalButton(
            onClick = onClick,
            shapes = ButtonDefaults.shapes(),
            modifier = modifier,
            enabled = enabled,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = surface, contentColor = active,
                disabledContainerColor = inactive, disabledContentColor = colors.disabledContentColor),
            contentPadding = contentPadding,
            content = content,
        )
        return
    }
    WithSafeSquircle {
        MiuixButton(
            onClick = onClick,
            modifier = modifier.minimumInteractiveComponentSize(),
            enabled = enabled,
            cornerRadius = tokens.corner(Corner.CONTROL),
            minWidth = 48.dp,
            minHeight = 40.dp,
            insideMargin = contentPadding,
            colors = MiuixButtonDefaults.buttonColors(
                color = surface,
                disabledColor = inactive,
                contentColor = active,
                disabledContentColor = colors.disabledContentColor,
            ),
        ) { HyperButtonContent(if (enabled) active else colors.disabledContentColor) { content() } }
    }
}

/** Miuix and Material keep separate content color and text style locals; buttons need both to agree. */
@Composable
internal fun HyperButtonContent(
    color: Color,
    style: TextStyle = MaterialTheme.typography.titleSmall,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides color) {
        ProvideTextStyle(style, content)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ThetaIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = Color.Unspecified,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    if (!tokens.hyper) {
        IconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            modifier = modifier,
            enabled = enabled,
            colors = if (contentColor == Color.Unspecified) IconButtonDefaults.iconButtonColors()
                else IconButtonDefaults.iconButtonColors(contentColor = contentColor),
            content = content,
        )
        return
    }
    val active = if (contentColor == Color.Unspecified) colors.onSurface else contentColor
    WithSafeSquircle {
        MiuixIconButton(
            onClick = onClick,
            // Miuix removes the click semantics with the click; without this TalkBack reads a plain picture.
            modifier = (if (enabled) modifier else modifier.semantics(mergeDescendants = true) {
                role = Role.Button
                disabled()
            }).minimumInteractiveComponentSize(),
            enabled = enabled,
            cornerRadius = tokens.corner(Corner.CONTROL),
        ) {
            CompositionLocalProvider(
                LocalContentColor provides if (enabled) active else colors.disabledContentColor, content = content)
        }
    }
}

/** One entry of a [ThetaDropdownMenu]. */
@Composable
internal fun ThetaMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    if (!LocalThetaThemeTokens.current.hyper) {
        DropdownMenuItem(text = text, onClick = onClick, modifier = modifier, leadingIcon = leadingIcon,
            trailingIcon = trailingIcon, enabled = enabled)
        return
    }
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.widthIn(min = MiuixDropdownDefaults.MinWidth)
            .heightIn(min = 48.dp)
            .clickable(source, LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = MiuixDropdownDefaults.InsideHorizontalPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) colors.onSurface else colors.disabledContentColor) {
            leadingIcon?.invoke()
            ProvideTextStyle(MaterialTheme.typography.bodyLarge) { Box(Modifier.weight(1f, fill = false)) { text() } }
            trailingIcon?.invoke()
        }
    }
}

/** The "opens another page" arrow. Same glyph, size and tint on every row of a style. */
@Composable
internal fun ThetaRowArrow(modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val tint = if (enabled) colors.onSurfaceVariant.copy(alpha = 0.7f) else colors.disabledContentColor
    if (LocalThetaThemeTokens.current.hyper) {
        Icon(rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward), null, modifier.size(16.dp), tint = tint)
    } else {
        Icon(painterResource(R.drawable.ic_settings_chevron), null, modifier.size(16.dp), tint = tint)
    }
}

/** Tools docked in the composer. Material gives each a tonal plate; Miuix keeps them bare on the cabin. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ThetaAccessoryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    if (LocalThetaThemeTokens.current.hyper) {
        ThetaIconButton(onClick, modifier, enabled, MaterialTheme.colorScheme.onSurfaceVariant, content)
    } else {
        FilledTonalIconButton(onClick = onClick, shapes = IconButtonDefaults.shapes(), modifier = modifier,
            enabled = enabled, content = content)
    }
}

/** A labelled shortcut that acts immediately and holds no selection. */
@Composable
internal fun ThetaActionChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    label: @Composable () -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    if (!tokens.hyper) {
        AssistChip(onClick = onClick, label = label, modifier = modifier, leadingIcon = leadingIcon,
            shape = tokens.shape(Corner.CONTROL),
            colors = AssistChipDefaults.assistChipColors(containerColor = tokens.capsuleContainer, labelColor = tokens.onCapsule))
        return
    }
    WithSafeSquircle {
        MiuixButton(
            onClick = onClick,
            modifier = modifier.minimumInteractiveComponentSize(),
            cornerRadius = tokens.corner(Corner.CONTROL),
            minWidth = 48.dp,
            minHeight = 40.dp,
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            colors = MiuixButtonDefaults.buttonColors(color = tokens.capsuleContainer, contentColor = tokens.onCapsule),
        ) {
            HyperButtonContent(tokens.onCapsule) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    leadingIcon?.invoke()
                    label()
                }
            }
        }
    }
}

/** The one search box: filled pill with subtle focus ring, so it reads as search across light, dark, drawers, and glass modals. */
@Composable
internal fun ThetaSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    elevatedOnSurface: Boolean = false,
    onClear: () -> Unit = { onQueryChange(String()) },
) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        interactionSource = source,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = if (enabled) colors.onSurface else colors.disabledContentColor),
        cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        decorationBox = { field ->
            ThetaSearchFrame(focused = focused, elevatedOnSurface = elevatedOnSurface) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                    field()
                }
                if (query.isNotEmpty()) ThetaIconButton(onClick = onClear, enabled = enabled, contentColor = colors.onSurfaceVariant) {
                    if (LocalThetaThemeTokens.current.hyper) {
                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1), stringResource(R.string.chat_search_clear), Modifier.size(18.dp))
                    } else {
                        Icon(painterResource(R.drawable.ic_chat_remove_image), stringResource(R.string.chat_search_clear), Modifier.size(18.dp))
                    }
                }
            }
        },
    )
}

/** The resting look of [ThetaSearchField] for places that open their search on tap. */
@Composable
internal fun ThetaSearchEntry(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    elevatedOnSurface: Boolean = false,
) {
    ThetaSearchFrame(modifier, Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        elevatedOnSurface = elevatedOnSurface) {
        Text(text, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ThetaSearchFrame(
    modifier: Modifier = Modifier,
    interaction: Modifier = Modifier,
    focused: Boolean = false,
    elevatedOnSurface: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val inGlassOverlay = LocalThetaInGlassOverlay.current
    val container = when {
        !tokens.hyper -> colors.surfaceContainerHigh
        inGlassOverlay -> if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
        elevatedOnSurface -> if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLowest
        isDark -> colors.surfaceContainerLow
        else -> colors.surfaceContainerLowest
    }
    val restingBorder = when {
        inGlassOverlay -> if (isDark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)
        isDark -> Color.White.copy(alpha = 0.08f)
        else -> colors.outlineVariant.copy(alpha = 0.30f)
    }
    val borderColor by animateColorAsState(if (focused) colors.primary else restingBorder, tween(160))
    val borderWidth by animateDpAsState(if (focused) 1.5.dp else 0.5.dp, tween(160))
    val iconTint by animateColorAsState(if (focused) colors.primary else colors.onSurfaceVariant, tween(160))
    val borderMod = if (tokens.hyper || focused) {
        Modifier.border(borderWidth, borderColor, CircleShape)
    } else Modifier
    Row(
        modifier.fillMaxWidth().clip(CircleShape).background(container).then(borderMod).then(interaction)
            .heightIn(min = 48.dp).padding(start = 14.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (tokens.hyper) {
            Icon(rememberSymbolPainter(MiuixIcons.Symbol.Search), null, Modifier.size(18.dp), tint = iconTint)
        } else {
            Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp), tint = iconTint)
        }
        content()
    }
}
