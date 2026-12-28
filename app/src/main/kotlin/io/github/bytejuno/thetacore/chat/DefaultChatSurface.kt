package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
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
internal fun DefaultChatSurface(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    autoStartVoiceToken: Int = 0,
    drawerDismissToken: Int = 0,
) {
    io.github.bytejuno.thetacore.voice.VoiceHoldHost {
        when (LocalThetaThemeTokens.current.uiStyle) {
            io.github.bytejuno.thetacore.ui.theme.UiStyle.HYPER -> MiuixChatShell(snapshot, actions, autoStartVoiceToken, drawerDismissToken)
            io.github.bytejuno.thetacore.ui.theme.UiStyle.MATERIAL3 -> Md3ChatShell(snapshot, actions, autoStartVoiceToken, drawerDismissToken)
        }
    }
}

@Composable
internal fun ChatNavigationHost(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    drawerDismissToken: Int = 0,
    content: @Composable (openDrawer: () -> Unit, sidebarDockedOpen: Boolean, openModel: () -> Unit) -> Unit,
) {
    val state = snapshot.chat
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val drawer = rememberSaveable(saver = AnchoredDraggableState.Saver<DrawerValue>()) {
        AnchoredDraggableState(DrawerValue.Closed)
    }
    var dockedOpen by rememberSaveable { mutableStateOf(true) }
    val motion = remember { spring<Float>(dampingRatio = 1f, stiffness = 146f, visibilityThreshold = .5f) }
    val fling = AnchoredDraggableDefaults.flingBehavior(state = drawer, positionalThreshold = { it / 2 }, animationSpec = motion)
    val visible by remember(drawer) { derivedStateOf { drawer.offset > .5f } }
    val dim = if (isDark) .34f else .16f
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.35f else 0.25f)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var modelSheet by rememberSaveable { mutableStateOf(false) }
    var inspecting by remember(state.sessionId, drawerDismissToken) { mutableStateOf(false) }
    val openInspector: (() -> Unit)? = if (state.sessionId == null || state.loading) null else remember(state.sessionId, drawerDismissToken, focus) { {
        focus.clearFocus()
        inspecting = true
    } }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val navEnabled = !state.loading && !snapshot.models.saving && !snapshot.persona.busy
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val isDocked = useDockedChatSidebar(maxWidth.value)
        LaunchedEffect(isDocked) {
            if (isDocked) drawer.snapTo(DrawerValue.Closed)
        }
        LaunchedEffect(drawer.targetValue, isDocked) {
            if (!isDocked && drawer.targetValue == DrawerValue.Open) focus.clearFocus()
        }
        LaunchedEffect(state.error, isDocked) {
            if (!isDocked && state.error != null && visible) drawer.animateTo(DrawerValue.Closed, motion)
        }
        var lastSessionId by rememberSaveable { mutableStateOf(state.sessionId) }
        LaunchedEffect(state.sessionId, isDocked) {
            val previous = lastSessionId
            lastSessionId = state.sessionId
            if (!isDocked && previous != null && state.sessionId != previous && drawer.currentValue != DrawerValue.Closed) {
                drawer.snapTo(DrawerValue.Closed)
            }
        }
        LaunchedEffect(drawerDismissToken, isDocked) {
            if (!isDocked && drawerDismissToken > 0 && drawer.currentValue != DrawerValue.Closed) {
                drawer.snapTo(DrawerValue.Closed)
            }
        }
        fun closeDrawer(action: () -> Unit) {
            if (isDocked) action()
            else scope.launch {
                try {
                    drawer.animateTo(DrawerValue.Closed, motion)
                } finally {
                    action()
                }
            }
        }
        fun navigateFromDrawer(action: () -> Unit) {
            focus.clearFocus()
            action()
        }
        val toggleDrawer: () -> Unit = {
            if (isDocked) {
                if (!dockedOpen) focus.clearFocus()
                dockedOpen = !dockedOpen
            } else {
                scope.launch { drawer.animateTo(DrawerValue.Open, motion) }
            }
        }
        val dismiss: () -> Unit = { closeDrawer {} }
        BackHandler(!isDocked && visible && io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive.current, dismiss)
        if (isDocked) {
            val sidebarWidth = dockedChatSidebarWidthDp(maxWidth.value).dp
            val animatedSidebarWidth by animateDpAsState(
                targetValue = if (dockedOpen) sidebarWidth else 0.dp,
                animationSpec = spring(dampingRatio = 1f, stiffness = 260f),
            )
            Row(Modifier.fillMaxSize()) {
                if (animatedSidebarWidth > 0.5.dp) {
                    Box(Modifier.width(animatedSidebarWidth).fillMaxHeight().clipToBounds()) {
                        Row(Modifier.requiredWidth(sidebarWidth).fillMaxHeight()) {
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                val drawerBody: @Composable ColumnScope.() -> Unit = {
                                    ChatSessionDrawer(snapshot, actions, dockedOpen, ::closeDrawer, delete = { deleting = it },
                                        navigateFromDrawer = ::navigateFromDrawer)
                                }
                                when (tokens.uiStyle) {
                                    io.github.bytejuno.thetacore.ui.theme.UiStyle.HYPER -> MiuixSessionDrawer(docked = true, content = drawerBody)
                                    io.github.bytejuno.thetacore.ui.theme.UiStyle.MATERIAL3 -> Md3SessionDrawer(docked = true, content = drawerBody)
                                }
                            }
                            Box(Modifier.width(0.5.dp).fillMaxHeight().background(dividerColor))
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    CompositionLocalProvider(LocalOpenInspector provides openInspector) {
                        content(toggleDrawer, dockedOpen, { modelSheet = true })
                    }
                }
            }
        } else {
            Layout(
                modifier = Modifier.fillMaxSize().clipToBounds()
                    .anchoredDraggable(drawer, Orientation.Horizontal, flingBehavior = fling),
                content = {
                    Box(if (visible) Modifier else Modifier.clearAndSetSemantics {}) {
                        val drawerBody: @Composable ColumnScope.() -> Unit = {
                            ChatSessionDrawer(snapshot, actions, visible, ::closeDrawer, delete = { deleting = it },
                                navigateFromDrawer = ::navigateFromDrawer)
                        }
                        when (tokens.uiStyle) {
                            io.github.bytejuno.thetacore.ui.theme.UiStyle.HYPER -> MiuixSessionDrawer(content = drawerBody)
                            io.github.bytejuno.thetacore.ui.theme.UiStyle.MATERIAL3 -> Md3SessionDrawer(content = drawerBody)
                        }
                    }
                    Box(Modifier.fillMaxSize()) {
                        Box(if (visible || inspecting) Modifier.clearAndSetSemantics {} else Modifier.inspectorSwipe(openInspector)) {
                            CompositionLocalProvider(LocalOpenInspector provides openInspector) {
                                content(toggleDrawer, false, { modelSheet = true })
                            }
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
        }
    }
    if (inspecting && openInspector != null) SessionInspector(snapshot, actions, { modelSheet = true }) { inspecting = false }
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
