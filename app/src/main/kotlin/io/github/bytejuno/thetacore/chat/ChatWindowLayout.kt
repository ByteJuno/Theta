package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.*
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

// Use the space remaining after IME/insets, not orientation: split windows need this too.
internal fun compactChatWindow(availableHeightDp: Float, fontScale: Float): Boolean =
    availableHeightDp < 480f * fontScale.coerceAtLeast(1f)

internal val TabletSidebarBreakpoint = 600.dp

internal fun useDockedChatSidebar(availableWidthDp: Float): Boolean =
    availableWidthDp >= TabletSidebarBreakpoint.value

internal fun dockedChatSidebarWidthDp(availableWidthDp: Float): Float =
    minOf(308f, availableWidthDp * 0.42f)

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
