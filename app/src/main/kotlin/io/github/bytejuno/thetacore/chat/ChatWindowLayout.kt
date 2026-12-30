package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.focusGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

// Use the space remaining after IME/insets, not orientation: split windows need this too.
internal fun compactChatWindow(availableHeightDp: Float, fontScale: Float): Boolean =
    availableHeightDp < 480f * fontScale.coerceAtLeast(1f)

// The sliding and docked panes share a centerline, even when only one has a two-line title.
@Composable
internal fun Modifier.chatHeaderRow(): Modifier {
    val type = MaterialTheme.typography
    val measurer = rememberTextMeasurer()
    val sample = uiStrings().get(R.string.app_name)
    val density = LocalDensity.current
    // Font metrics can exceed the nominal lineHeight. Use the same two-line budget in every
    // pane, rounding each line and padding separately just as Row and Column do.
    val height = remember(type, density, measurer, sample) {
        with(density) {
            fun line(style: TextStyle) = measurer.measure(sample, style, maxLines = 1).size.height
            val inspector = line(type.titleMedium) + line(type.bodySmall)
            val model = line(type.titleSmall.copy(fontWeight = FontWeight.SemiBold)) + 1.dp.roundToPx() +
                maxOf(12.dp.roundToPx(), line(type.labelSmall.copy(fontSize = 11.sp))) + 2 * 6.dp.roundToPx()
            maxOf(60.dp, maxOf(inspector, model).toDp() + 2.dp)
        }
    }
    return fillMaxWidth().heightIn(min = height)
}

@Composable
internal fun Modifier.chatHeaderInsets(): Modifier = windowInsetsPadding(
    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))

internal val ChatReadingInset = 16.dp
internal val ChatComposerInset = 12.dp
internal val ChatChromeGap = 6.dp

internal val TabletSidebarBreakpoint = 600.dp

internal fun useDockedChatSidebar(availableWidthDp: Float): Boolean =
    availableWidthDp >= TabletSidebarBreakpoint.value

internal fun modalChatSidebarWidthDp(availableWidthDp: Float): Float =
    minOf(340f, availableWidthDp * 0.84f, (availableWidthDp - 56f).coerceAtLeast(0f))

internal fun dockedChatSidebarWidthDp(availableWidthDp: Float): Float =
    minOf(308f, availableWidthDp * 0.42f)

// Preserve at least the chat width available at the two-pane breakpoint.
internal fun canShowBothChatSidebars(availableWidthDp: Float): Boolean {
    val minimumChat = TabletSidebarBreakpoint.value - dockedChatSidebarWidthDp(TabletSidebarBreakpoint.value)
    return availableWidthDp - 2 * dockedChatSidebarWidthDp(availableWidthDp) >= minimumChat
}

@Composable
internal fun ChatWindowLayout(
    horizontalPadding: Boolean = true,
    content: @Composable ColumnScope.(Boolean) -> Unit,
) {
    // IME insets are window-wide. The drawer and chat are siblings, including on tablets.
    // Keep the inset through focus loss until the keyboard has actually finished closing.
    var chatFocused by remember { mutableStateOf(false) }
    var releasingIme by remember { mutableStateOf(false) }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(chatFocused, releasingIme, ime, density) {
        if (!chatFocused && releasingIme) {
            snapshotFlow { ime.getBottom(density) }.first { it == 0 }
            releasingIme = false
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().onFocusChanged { focus ->
        if (chatFocused != focus.hasFocus) {
            releasingIme = !focus.hasFocus && ime.getBottom(density) > 0
            chatFocused = focus.hasFocus
        }
    }.focusGroup()) {
        val compact = compactChatWindow(maxHeight.value, LocalDensity.current.fontScale)
        Column(
            Modifier.fillMaxSize()
                // Consume the navigation bar outside the measured composer. Otherwise its
                // height shrinks as IME padding grows, triggering an extra tail scroll.
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                .then(if (chatFocused || releasingIme) Modifier.imePadding() else Modifier)
                .padding(horizontal = if (!horizontalPadding) 0.dp else if (compact) 8.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
        ) { content(compact) }
    }
}
