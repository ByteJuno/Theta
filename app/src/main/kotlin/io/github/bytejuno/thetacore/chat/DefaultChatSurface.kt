package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaMotionTarget
import io.github.bytejuno.thetacore.uiStrings
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    content: @Composable (openDrawer: () -> Unit, sidebarDockedOpen: Boolean, openModel: () -> Unit, trail: ChatTrailState) -> Unit,
) {
    val state = snapshot.chat
    val strings = uiStrings()
    val isDark = MaterialTheme.colorScheme.surface.luminance() < .5f
    var dockedOpen by rememberSaveable { mutableStateOf(true) }
    val dim = if (isDark) .34f else .16f
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.35f else 0.25f)
    val focus = LocalFocusManager.current
    var modelSheet by rememberSaveable(state.sessionId, snapshot.remote != null) { mutableStateOf(false) }
    val board = rememberTaskBoard(state, actions)
    val goal = rememberGoalSheet(state, actions)
    val trail = rememberChatTrail(state.sessionId)
    val canInspect = snapshot.remote != null || (state.sessionId != null && !state.loading)
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val drawerChat = snapshot.remote?.drawer?.chat ?: state
    val navEnabled = !drawerChat.loading && !snapshot.models.saving && !snapshot.persona.busy
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val isDocked = useDockedChatSidebar(maxWidth.value)
        // Dispose any in-flight gesture and settle animation with the previous conversation.
        val drawer = key(state.sessionId, canInspect, drawerDismissToken, isDocked) {
            val scope = rememberCoroutineScope()
            rememberSaveable(saver = Saver(
                save = { it.progress.roundToInt() },
                restore = { ChatDrawerMotion(scope, it.toFloat()) },
            )) { ChatDrawerMotion(scope) }
        }
        var dockedDetails by remember(drawer) { mutableStateOf(false) }
        val both = canShowBothChatSidebars(maxWidth.value)
        val showLeft = dockedOpen && (!dockedDetails || both)
        val openInspector: (() -> Unit)? = if (!canInspect) null else remember(drawer, focus) { {
            focus.clearFocus()
            if (isDocked) dockedDetails = !dockedDetails
            else drawer.openDetails()
        } }
        val closeInspector: () -> Unit = {
            focus.clearFocus()
            if (isDocked) dockedDetails = false
            else drawer.close()
        }
        val inspector: @Composable () -> Unit = {
            key(drawer) { SessionInspector(snapshot, actions, goal, board, trail, isDocked, closeInspector) }
        }
        LaunchedEffect(drawer, drawer.visible) {
            if (drawer.visible) focus.clearFocus()
        }
        LaunchedEffect(state.error, drawer) {
            if (state.error != null && drawer.sessionsVisible) drawer.close()
        }
        fun closeDrawer(action: () -> Unit) {
            if (isDocked) action() else drawer.close(action)
        }
        fun navigateFromDrawer(action: () -> Unit) {
            focus.clearFocus()
            action()
        }
        val toggleDrawer: () -> Unit = {
            if (isDocked) {
                if (!showLeft) focus.clearFocus()
                if (!both) dockedDetails = false
                dockedOpen = !showLeft
            } else {
                drawer.openSessions()
            }
        }
        val openModel: () -> Unit = if (snapshot.remote == null) ({ modelSheet = true })
            else snapshot.remote.configure ?: openInspector ?: {}
        val sessions: @Composable () -> Unit = {
            ChatDrawerSheet(docked = isDocked) {
                ChatSessionDrawer(snapshot.remote?.drawer ?: snapshot, snapshot.remote?.navigation ?: actions, if (isDocked) showLeft else drawer.sessionsVisible,
                    ::closeDrawer, delete = { deleting = it }, navigateFromDrawer = ::navigateFromDrawer)
            }
        }
        if (isDocked) {
            val sidebarWidth = dockedChatSidebarWidthDp(maxWidth.value).dp
            val animatedSidebarWidth by animateDpAsState(
                targetValue = if (showLeft) sidebarWidth else 0.dp,
                animationSpec = spring(dampingRatio = 1f, stiffness = 260f),
            )
            val animatedDetailsWidth by animateDpAsState(
                targetValue = if (dockedDetails) sidebarWidth else 0.dp,
                animationSpec = spring(dampingRatio = 1f, stiffness = 260f),
            )
            Row(Modifier.fillMaxSize()) {
                if (animatedSidebarWidth > 0.5.dp) {
                    Box(Modifier.width(animatedSidebarWidth).fillMaxHeight().clipToBounds()) {
                        Row(Modifier.wrapContentWidth(Alignment.End, unbounded = true).width(sidebarWidth).fillMaxHeight()) {
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                sessions()
                            }
                            Box(Modifier.width(0.5.dp).fillMaxHeight().background(dividerColor))
                        }
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight().dockedInspectorSwipe(openInspector.takeUnless { dockedDetails })) {
                    CompositionLocalProvider(LocalOpenInspector provides openInspector) {
                        content(toggleDrawer, showLeft, openModel, trail)
                    }
                }
                if (animatedDetailsWidth > .5.dp && canInspect) {
                    Box(Modifier.width(animatedDetailsWidth).fillMaxHeight().clipToBounds()) {
                        Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(sidebarWidth).fillMaxHeight()) {
                            Box(Modifier.width(.5.dp).fillMaxHeight().background(dividerColor))
                            ThetaMotionTarget(dockedDetails, Modifier.weight(1f)) { inspector() }
                        }
                    }
                }
            }
        } else {
            ChatSlidingDrawers(drawer, modalChatSidebarWidthDp(maxWidth.value).dp, dim, canInspect, sessions, inspector) {
                CompositionLocalProvider(LocalOpenInspector provides openInspector) {
                    content(toggleDrawer, false, openModel, trail)
                }
            }
        }
        BackHandler((dockedDetails || drawer.visible) && LocalThetaPageActive.current, closeInspector)
    }
    if (modelSheet && snapshot.remote == null) ChatModelSheet(snapshot, actions) { modelSheet = false }
    deleting?.let { id ->
        val deleteEnabled = navEnabled && id !in drawerChat.activeSessionIds && !(id == drawerChat.sessionId && (drawerChat.active || drawerChat.pending))
        ThetaConfirmDialog(
            title = strings.get(R.string.chat_delete_session),
            message = strings.get(R.string.chat_delete_session_confirm),
            confirmLabel = strings.get(R.string.chat_delete_session),
            dismissLabel = strings.get(R.string.chat_close),
            confirmEnabled = deleteEnabled,
            destructive = true,
            onConfirm = { deleting = null; (snapshot.remote?.navigation ?: actions).deleteSession(id) },
            onDismiss = { deleting = null },
        )
    }
}

// Positive progress reveals sessions, negative progress reveals details. Latch the side once
// per drag so a reversal can close a drawer without pulling the opposite one into view.
private class ChatDrawerMotion(private val scope: CoroutineScope, initial: Float = 0f) {
    var progress by mutableFloatStateOf(initial)
        private set
    val sessionsVisible by derivedStateOf { progress > 0f }
    val detailsVisible by derivedStateOf { progress < 0f }
    val visible by derivedStateOf { progress != 0f }
    private var side = 0f
    private var animation: Job? = null

    fun start() {
        animation?.cancel()
        side = progress.sign
    }

    fun drag(delta: Float, canInspect: Boolean) {
        if (side == 0f) side = delta.sign
        if (side < 0f && !canInspect) return
        progress = side * ((progress + delta) * side).coerceIn(0f, 1f)
    }

    fun settle(velocity: Float, width: Float, threshold: Float, canInspect: Boolean) {
        val open = if (abs(velocity) >= threshold) velocity * side > 0f else abs(progress) >= .5f
        val target = if (open && (side > 0f || canInspect)) side else 0f
        moveTo(target, velocity / width)
    }

    fun openSessions() = moveTo(1f)
    fun openDetails() = moveTo(-1f)
    fun close(then: () -> Unit = {}) = moveTo(0f, then = then)

    private fun moveTo(target: Float, velocity: Float = 0f, then: () -> Unit = {}) {
        animation?.cancel()
        animation = scope.launch {
            try {
                val direction = if (target == 0f) progress.sign else target
                animate(progress, target, velocity, spring(dampingRatio = 1f, stiffness = 260f, visibilityThreshold = .001f)) { value, _ ->
                    progress = direction * (value * direction).coerceIn(0f, 1f)
                }
                progress = target
            } finally {
                then()
            }
        }
    }
}

@Composable
private fun ChatSlidingDrawers(
    drawer: ChatDrawerMotion,
    width: Dp,
    dim: Float,
    canInspect: Boolean,
    sessions: @Composable () -> Unit,
    inspector: @Composable () -> Unit,
    chat: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val panelWidth = with(density) { width.roundToPx() }
    val pixels = panelWidth.coerceAtLeast(1).toFloat()
    val threshold = with(density) { 125.dp.toPx() }
    // Child horizontal scrollers consume the gesture before this parent passes touch slop.
    val drag = remember(drawer, pixels) { DraggableState { drawer.drag(it / pixels, canInspect) } }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).clipToBounds().draggable(
        state = drag, orientation = Orientation.Horizontal,
        reverseDirection = LocalLayoutDirection.current == LayoutDirection.Rtl,
        onDragStarted = { drawer.start() },
        onDragStopped = { velocity -> drawer.settle(velocity, pixels, threshold, canInspect) },
    )) {
        // Use one rounded displacement for all three siblings. Keep the gesture host
        // stationary so both panels remain touchable beyond the translated page bounds.
        fun pageX() = (drawer.progress * panelWidth).roundToInt()
        Box(Modifier.width(width).fillMaxHeight().align(Alignment.CenterStart)
            .offset { IntOffset(pageX() - panelWidth, 0) }
            .then(if (drawer.sessionsVisible) Modifier else Modifier.clearAndSetSemantics {})) { sessions() }
        Box(Modifier.fillMaxSize().offset { IntOffset(pageX(), 0) }) {
            Box(Modifier.fillMaxSize().then(if (drawer.visible) Modifier.clearAndSetSemantics {} else Modifier)) {
                chat()
            }
            if (drawer.visible) {
                Box(Modifier.matchParentSize().drawBehind { drawRect(Color.Black, alpha = dim * abs(drawer.progress)) }
                    .clickable(interactionSource = null, indication = null,
                        onClickLabel = androidx.compose.ui.res.stringResource(android.R.string.cancel)) { drawer.close() })
            }
        }
        if (drawer.detailsVisible && canInspect) {
            Box(Modifier.width(width).fillMaxHeight().align(Alignment.CenterEnd)
                .offset { IntOffset(pageX() + panelWidth, 0) }) { inspector() }
        }
    }
}

@Composable
internal fun ChatDrawerSheet(
    docked: Boolean = false,
    end: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val corner = tokens.drawerCorner
    val shape = when {
        docked -> RectangleShape
        end -> RoundedCornerShape(topStart = corner, bottomStart = corner)
        else -> RoundedCornerShape(topEnd = corner, bottomEnd = corner)
    }
    val edge = if (end) WindowInsetsSides.End else WindowInsetsSides.Start
    ModalDrawerSheet(
        modifier = Modifier.fillMaxSize(),
        drawerContainerColor = if (tokens.hyper && colors.surface.luminance() >= .5f) colors.surface else colors.surfaceContainerLow,
        drawerShape = shape,
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + edge),
        content = content,
    )
}
