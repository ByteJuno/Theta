package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefaultChatSurface(snapshot: ChatUiSnapshot, actions: ChatUiActions, autoStartVoiceToken: Int = 0) {
    io.github.bytejuno.thetacore.voice.VoiceHoldHost {
        when (LocalThetaThemeTokens.current.uiStyle) {
            io.github.bytejuno.thetacore.ui.theme.UiStyle.HYPER -> MiuixChatShell(snapshot, actions, autoStartVoiceToken)
            io.github.bytejuno.thetacore.ui.theme.UiStyle.MATERIAL3 -> Md3ChatShell(snapshot, actions, autoStartVoiceToken)
        }
    }
}

@Composable
internal fun ChatNavigationHost(snapshot: ChatUiSnapshot, actions: ChatUiActions,
    content: @Composable (openDrawer: () -> Unit, openModel: () -> Unit) -> Unit) {
    val state = snapshot.chat
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val drawer = rememberSaveable(saver = AnchoredDraggableState.Saver<DrawerValue>()) {
        AnchoredDraggableState(DrawerValue.Closed)
    }
    val motion = remember { spring<Float>(dampingRatio = 1f, stiffness = 146f, visibilityThreshold = .5f) }
    val fling = AnchoredDraggableDefaults.flingBehavior(state = drawer, positionalThreshold = { it / 2 }, animationSpec = motion)
    val visible by remember(drawer) { derivedStateOf { drawer.offset > .5f } }
    val dim = if (MaterialTheme.colorScheme.surface.luminance() < .5f) .34f else .16f
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    LaunchedEffect(drawer.targetValue) {
        if (drawer.targetValue == DrawerValue.Open) focus.clearFocus()
    }
    LaunchedEffect(state.error) {
        if (state.error != null && visible) drawer.animateTo(DrawerValue.Closed, motion)
    }
    var modelSheet by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val navEnabled = !state.loading && !snapshot.models.saving && !snapshot.persona.busy
    fun closeDrawer(action: () -> Unit) { scope.launch { drawer.animateTo(DrawerValue.Closed, motion); action() } }
    val dismiss: () -> Unit = { closeDrawer {} }
    BackHandler(visible && io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive.current, dismiss)
    Layout(
        modifier = Modifier.fillMaxSize().clipToBounds()
            .anchoredDraggable(drawer, Orientation.Horizontal, flingBehavior = fling),
        content = {
            Box(if (visible) Modifier else Modifier.clearAndSetSemantics {}) {
                val drawerBody: @Composable ColumnScope.() -> Unit = {
                    ChatSessionDrawer(snapshot, actions, visible, ::closeDrawer, delete = { deleting = it })
                }
                when (tokens.uiStyle) {
                    io.github.bytejuno.thetacore.ui.theme.UiStyle.HYPER -> MiuixSessionDrawer(drawerBody)
                    io.github.bytejuno.thetacore.ui.theme.UiStyle.MATERIAL3 -> Md3SessionDrawer(drawerBody)
                }
            }
            Box(Modifier.fillMaxSize()) {
                Box(if (visible) Modifier.clearAndSetSemantics {} else Modifier) {
                    content({ scope.launch { drawer.animateTo(DrawerValue.Open, motion) } }, { modelSheet = true })
                }
                if (visible) {
                    Box(Modifier.matchParentSize().drawBehind {
                        val fraction = drawer.progress(DrawerValue.Closed, DrawerValue.Open)
                        drawRect(Color.Black, alpha = dim * fraction)
                    }.clickable(interactionSource = null, indication = null, onClickLabel = androidx.compose.ui.res.stringResource(android.R.string.cancel), onClick = dismiss))
                }
            }
        },
    ) { children, constraints ->
        val panel = children[0].measure(constraints.copy(minWidth = 0))
        val page = children[1].measure(constraints)
        drawer.updateAnchors(DraggableAnchors {
            DrawerValue.Closed at 0f
            DrawerValue.Open at panel.width.toFloat()
        })
        layout(page.width, page.height) {
            // Read during placement only: dragging never reflows the conversation.
            val x = drawer.requireOffset().roundToInt().coerceIn(0, panel.width)
            panel.placeRelativeWithLayer(x - panel.width, 0) {
                clip = true
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
            }
            page.placeRelativeWithLayer(x, 0)
        }
    }
    if (modelSheet) ChatModelSheet(snapshot, actions) { modelSheet = false }
    deleting?.let { id ->
        val deleteEnabled = navEnabled && id !in state.activeSessionIds && !(id == state.sessionId && (state.active || state.pending))
        ThetaConfirmDialog(
            title = strings.get(R.string.chat_delete_session),
            message = strings.get(R.string.chat_delete_session_confirm),
            confirmLabel = strings.get(R.string.chat_delete_session),
            dismissLabel = strings.get(R.string.chat_close),
            confirmEnabled = deleteEnabled,
            destructive = true,
            onConfirm = { deleting = null; actions.deleteSession(id) },
            onDismiss = { deleting = null },
        )
    }
}

