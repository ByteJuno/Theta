package io.github.bytejuno.thetacore.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.sin

internal enum class MascotSpot { WELCOME, DRAWER, ABOUT }
internal enum class MascotMove(val duration: Int) {
    GREET(940), GLANCE(1520), WINK(860), STRETCH(1620), BOUNCE(760), SHIMMY(980), WORK(790),
}

// Ease in and out of each gesture, with optional holds. All moves begin and end at rest.
private fun Float.pulse(start: Float, peak: Float, end: Float, hold: Float = peak): Float {
    if (this <= start || this >= end) return 0f
    val f = when {
        this < peak -> (this - start) / (peak - start)
        this <= hold -> 1f
        else -> (end - this) / (end - hold)
    }
    return f * f * (3f - 2f * f)
}

internal fun mascotGesture(move: MascotMove, progress: Float, direction: Float = 1f): ThetaMascotPose {
    val p = progress.coerceIn(0f, 1f)
    if (p == 0f || p == 1f) return ThetaMascotPose()
    val sway = sin(2.0 * PI * p).toFloat()
    val lift = p.pulse(0f, .32f, 1f, .58f)
    return when (move) {
        MascotMove.GREET -> {
            val dip = p.pulse(0f, .16f, .34f) + .5f * p.pulse(.42f, .54f, .72f)
            ThetaMascotPose(translateY = -2.6f * lift, scaleX = 1f + .075f * dip, scaleY = 1f - .14f * dip,
                tilt = direction * 8f * lift, lookX = direction * 3.5f * lift, lookY = 2f * dip,
                eyeScaleY = 1f - .85f * p.pulse(.07f, .16f, .28f), antennaRotation = -20f * sway, glow = lift)
        }
        MascotMove.GLANCE -> {
            val gaze = direction * (p.pulse(0f, .14f, .46f, .34f) - p.pulse(.4f, .54f, 1f, .8f))
            val blink = p.pulse(.32f, .39f, .46f) + p.pulse(.8f, .86f, .95f)
            ThetaMascotPose(lookX = gaze * 6f, lookY = -1.8f * lift, tilt = gaze * 4.5f,
                antennaRotation = -gaze * 15f, eyeScaleY = 1f - .83f * blink)
        }
        MascotMove.WINK -> ThetaMascotPose(tilt = -direction * 9f * lift, lookX = direction * 2f * lift,
            wink = p.pulse(.15f, .27f, .69f, .51f), antennaRotation = direction * 22f * sway,
            glow = lift, sparkle = p.pulse(.18f, .38f, .84f, .48f))
        MascotMove.STRETCH -> {
            val breath = p.pulse(0f, .32f, .6f) - .52f * p.pulse(.52f, .72f, 1f)
            ThetaMascotPose(scaleX = 1f + .056f * breath, scaleY = 1f - .10f * breath,
                eyeScaleY = 1f - .84f * p.pulse(.12f, .24f, .58f, .42f),
                antennaRotation = 17f * breath, lookY = 2.5f * breath, glow = p.pulse(.48f, .73f, 1f))
        }
        MascotMove.SHIMMY -> {
            val wiggle = direction * sin(4.0 * PI * p).toFloat() * p.pulse(0f, .14f, 1f, .59f)
            ThetaMascotPose(tilt = 10f * wiggle, lookX = -4f * wiggle, scaleY = 1f - .055f * wiggle * wiggle,
                antennaRotation = -27f * wiggle, glow = lift, sparkle = p.pulse(.52f, .7f, .98f))
        }
        MascotMove.BOUNCE, MascotMove.WORK -> {
            val playful = move == MascotMove.BOUNCE
            val hop = thetaMascotPose(p * THETA_HOP_DURATION_MS)
            // Leave headroom for the bulb and keep the landing inside the original slot.
            hop.copy(translateY = hop.translateY * .32f, scaleX = 1f + (hop.scaleX - 1f) * .68f,
                scaleY = 1f + (hop.scaleY - 1f) * .66f, tilt = direction * (if (playful) 6f else 2f) * sway,
                lookY = -2f * lift, glow = p.pulse(.39f, .64f, .95f),
                sparkle = if (playful) p.pulse(.06f, .34f, .72f) else 0f)
        }
    }
}

private val homeMoves = listOf(MascotMove.GREET, MascotMove.GLANCE, MascotMove.STRETCH, MascotMove.WINK, MascotMove.SHIMMY)
private val drawerMoves = listOf(MascotMove.WINK, MascotMove.GREET, MascotMove.GLANCE, MascotMove.STRETCH)
private val workingMoves = listOf(MascotMove.WORK, MascotMove.GLANCE, MascotMove.WORK, MascotMove.GREET)
private val reactions = listOf(MascotMove.BOUNCE, MascotMove.WINK, MascotMove.SHIMMY)

internal fun mascotRoutine(spot: MascotSpot, active: Boolean) = when {
    active -> workingMoves
    spot == MascotSpot.DRAWER -> drawerMoves
    else -> homeMoves
}

/** One drawable's clock. Cancelling a move also restores its silhouette before the next one. */
internal class MascotAnimation {
    var pose by mutableStateOf(ThetaMascotPose())
        private set

    suspend fun play(spot: MascotSpot, active: Boolean, taps: Int, motion: Float) {
        try {
            if (taps > 0) {
                val reaction = reactions[(taps - 1) % reactions.size]
                val direction = if (taps % 2 == 0) -1f else 1f
                Animatable(0f).animateTo(1f, tween(reaction.duration, easing = LinearEasing)) {
                    pose = mascotGesture(reaction, value, direction)
                }
                delay(if (active) 500L else 2400L)
            }
            val moves = mascotRoutine(spot, active)
            var index = if (spot == MascotSpot.ABOUT && !active && taps == 0) moves.lastIndex else taps % moves.size
            while (currentCoroutineContext().isActive) {
                val move = moves[index]
                val direction = if (index % 2 == 0) 1f else -1f
                val start = withInfiniteAnimationFrameNanos { it }
                do {
                    val elapsed = withInfiniteAnimationFrameNanos { it } - start
                    val progress = elapsed / (move.duration * motion * 1_000_000f)
                    pose = mascotGesture(move, progress, direction)
                } while (progress < 1f)
                // Sleep between gestures instead of driving a permanent frame clock.
                delay(if (active) 650L else if (spot == MascotSpot.DRAWER) 3400L else 2600L)
                index = (index + 1) % moves.size
            }
        } finally {
            pose = ThetaMascotPose()
        }
    }
}

/** Only prominent, standalone mascots opt in. Old replies and icons inside controls remain quiet. */
@Composable
internal fun PlayfulThetaMascot(spot: MascotSpot, modifier: Modifier, active: Boolean = false,
    animation: MascotAnimation = remember { MascotAnimation() }) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val motion = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var visible by remember { mutableStateOf(false) }
    val slot = modifier.onGloballyPositioned {
        val bounds = it.boundsInWindow()
        visible = bounds.width >= it.size.width * .5f && bounds.height >= it.size.height * .5f && !bounds.isEmpty
    }
    if (!visible || motion <= 0f || !LocalThetaPageActive.current || lifecycle != Lifecycle.State.RESUMED) {
        Image(painterResource(thetaMascotResource(dark)), contentDescription = null, modifier = slot)
        return
    }
    val label = uiStrings().get(R.string.mascot_play)
    var taps by remember(spot, active, motion) { mutableIntStateOf(0) }
    LaunchedEffect(animation, spot, active, taps, motion) { animation.play(spot, active, taps, motion) }
    val interactive = slot.clickable(interactionSource = null, indication = null, role = Role.Button) {
        taps++
    }.semantics { contentDescription = label }
    ThetaMascotCanvas(dark, interactive.graphicsLayer {}) { animation.pose }
}
