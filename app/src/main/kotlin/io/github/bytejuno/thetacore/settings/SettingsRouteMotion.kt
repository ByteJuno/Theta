package io.github.bytejuno.thetacore.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import io.github.bytejuno.thetacore.ui.theme.*

internal fun settingsForward(initial: SettingsNavigation, target: SettingsNavigation) = target.stack.size >= initial.stack.size

/** Route identity, saved page state and back ownership share the same destination key. */
@Composable
internal fun SettingsRouteMotion(navigation: SettingsNavigation, content: @Composable (SettingsDestination?) -> Unit) {
    val pages = rememberSaveableStateHolder()
    // A new search owns a fresh permission category. Keep it across Android settings and recreation.
    val inPermissions = SettingsDestination.DEVICE_PERMISSIONS in navigation.stack
    LaunchedEffect(inPermissions) {
        if (!inPermissions) pages.removeState(SettingsDestination.DEVICE_PERMISSIONS)
    }
    val style = LocalThetaThemeTokens.current.uiStyle
    AnimatedContent(navigation, contentKey = { it.current ?: SettingsDestination.CHAT },
        transitionSpec = {
            thetaPageTransition(settingsForward(initialState, targetState), style).apply {
                // Absolute depth keeps the outgoing child above its parent even after interrupted pushes.
                targetContentZIndex = targetState.stack.size.toFloat()
            }
        }) { route ->
        ThetaMotionTarget(route.current == navigation.current) {
            pages.SaveableStateProvider(route.current ?: SettingsDestination.CHAT) { content(route.current) }
        }
    }
}
