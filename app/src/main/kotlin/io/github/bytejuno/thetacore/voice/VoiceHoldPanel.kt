package io.github.bytejuno.thetacore.voice

import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

// Stay in the chat window: a focusable sheet would steal the microphone's pointer stream.
private val LocalHoldInput = staticCompositionLocalOf<MutableState<Dictation?>?> { null }
internal val LocalVoiceListeningState = staticCompositionLocalOf<MutableState<Boolean>?> { null }

@Composable
internal fun VoiceHoldHost(content: @Composable () -> Unit) {
    val active = remember { mutableStateOf<Dictation?>(null) }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalHoldInput provides active) { content() }
        active.value?.let { control ->
            BackHandler(control.holding) { control.release(aborted = true) }
            AnimatedVisibility(
                visible = control.holding,
                enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 8 },
                exit = fadeOut(tween(140)) + slideOutVertically(tween(140)) { it / 12 },
            ) {
                GeminiHoldOverlay(control)
            }
        }
    }
}

@Composable
internal fun ChatVoiceFeedback(control: Dictation) {
    val active = LocalHoldInput.current
    val listeningReporter = LocalVoiceListeningState.current
    if (active != null) DisposableEffect(active, control) {
        active.value = control
        onDispose { if (active.value === control) active.value = null }
    }
    LaunchedEffect(listeningReporter, control.listening) {
        listeningReporter?.value = control.listening
    }
    DisposableEffect(listeningReporter) {
        onDispose { listeningReporter?.value = false }
    }
    if (active == null || !control.holding) DictationFeedback(control)
}

@Composable
internal fun rememberGeminiShimmerPhase(active: Boolean): Float {
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    if (!active || motionScale <= 0f) return 0f
    val phase by rememberInfiniteTransition().animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
    )
    return phase
}

@Composable
internal fun geminiAccentBrush(
    active: Boolean,
    alert: Boolean = false,
    alpha: Float = 1f,
): Brush {
    val colors = MaterialTheme.colorScheme
    val phase = rememberGeminiShimmerPhase(active)
    val shift = 0.5f + 0.5f * sin(phase)
    val lead = if (alert) colors.error else colors.primary
    val mid = if (alert) colors.error.copy(alpha = 0.72f) else colors.tertiary
    val tail = if (alert) colors.error else colors.secondary
    return Brush.horizontalGradient(
        colorStops = arrayOf(
            0f to lead.copy(alpha = alpha * (0.55f + 0.35f * shift)),
            (0.28f + 0.24f * shift).coerceIn(0.15f, 0.85f) to mid.copy(alpha = alpha),
            (0.72f + 0.16f * (1f - shift)).coerceIn(0.35f, 0.95f) to lead.copy(alpha = alpha),
            1f to tail.copy(alpha = alpha * (0.55f + 0.35f * (1f - shift))),
        ),
    )
}

@Composable
internal fun GeminiLuminousHaloBar(
    active: Boolean,
    alert: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val brush = geminiAccentBrush(active = active, alert = alert, alpha = if (active) 0.95f else 0.65f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(if (active) 3.dp else 2.dp)
            .background(brush),
    )
}

@Composable
internal fun GeminiAuraGlow(
    active: Boolean,
    alert: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val phase = rememberGeminiShimmerPhase(active)
    val drift = 0.5f + 0.22f * sin(phase)
    val primaryGlow = if (alert) colors.error else colors.primary
    val secondaryGlow = if (alert) colors.error else colors.tertiary
    val peakAlpha = if (active) 0.34f else 0.16f
    Canvas(modifier.fillMaxWidth().height(14.dp)) {
        val center = Offset(size.width * drift, size.height)
        val radius = size.width * 0.68f
        drawRect(
            brush = Brush.radialGradient(
                0f to primaryGlow.copy(alpha = peakAlpha),
                0.45f to secondaryGlow.copy(alpha = peakAlpha * 0.55f),
                1f to Color.Transparent,
                center = center,
                radius = radius.coerceAtLeast(1f),
            ),
        )
    }
}

@Composable
internal fun GeminiInlineVoiceBar(control: Dictation) {
    val colors = MaterialTheme.colorScheme
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val isDark = colors.surface.luminance() < 0.5f
    val visible = control.listening || control.error != null
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(200)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(150)) + fadeOut(tween(120)),
    ) {
        val errorRes = control.error
        if (!control.listening && errorRes != null) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                shape = RoundedCornerShape(14.dp),
                color = colors.errorContainer.copy(alpha = if (isDark) 0.72f else 0.85f),
            ) {
                Text(
                    text = strings.get(errorRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onErrorContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        } else if (control.listening) {
            val cancel = control.cancelling
            val tone by animateColorAsState(if (cancel) colors.error else colors.primary, tween(120))
            val secondaryTone by animateColorAsState(if (cancel) colors.error.copy(alpha = 0.72f) else colors.tertiary, tween(120))
            val started = remember(control, control.listening) { SystemClock.elapsedRealtime() }
            var seconds by remember(control, control.listening) { mutableLongStateOf(0L) }
            LaunchedEffect(control, control.listening) {
                while (control.listening) {
                    delay(1000)
                    seconds = (SystemClock.elapsedRealtime() - started) / 1000
                }
            }
            val borderBrush = geminiAccentBrush(active = !cancel, alert = cancel, alpha = if (isDark) 0.78f else 0.62f)
            val cardBg = if (isDark) colors.surfaceContainerHighest.copy(alpha = 0.92f) else colors.surfaceContainerLowest.copy(alpha = 0.96f)
            val statusText = when {
                cancel -> strings.get(R.string.voice_hold_cancel)
                control.processing -> strings.get(R.string.voice_processing)
                control.preview.isNotBlank() -> control.preview.takeLast(140)
                else -> strings.get(R.string.voice_listening)
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                shape = RoundedCornerShape(18.dp),
                color = cardBg,
                border = BorderStroke(1.2.dp, borderBrush),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    GeminiLuminousHaloBar(active = !cancel && !control.processing, alert = cancel)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            GeminiVoiceWave(
                                primaryTint = tone,
                                secondaryTint = secondaryTone,
                                active = !control.processing,
                                paused = cancel,
                                bars = 9,
                                modifier = Modifier.width(56.dp).height(20.dp),
                            )
                            Text(
                                text = DateUtils.formatElapsedTime(seconds),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                                color = tone,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                            )
                            if (!control.holding) {
                                val cancelSource = remember { MutableInteractionSource() }
                                val cancelDesc = strings.get(R.string.cancel)
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .hyperPressScale(true, cancelSource)
                                        .clip(CircleShape)
                                        .background(colors.onSurface.copy(alpha = if (isDark) 0.10f else 0.06f))
                                        .clickable(
                                            role = Role.Button,
                                            interactionSource = cancelSource,
                                            indication = null,
                                            onClick = control::close,
                                        )
                                        .semantics { contentDescription = cancelDesc },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (hyper) {
                                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1), null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                                    } else {
                                        Icon(painterResource(R.drawable.ic_chat_remove_image), null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                                    }
                                }
                                val doneEnabled = !control.processing
                                val doneSource = remember { MutableInteractionSource() }
                                val doneDesc = strings.get(R.string.voice_stop_input)
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .hyperPressScale(doneEnabled, doneSource)
                                        .clip(CircleShape)
                                        .background(
                                            if (doneEnabled) colors.primaryContainer else colors.onSurface.copy(alpha = 0.08f),
                                        )
                                        .clickable(
                                            enabled = doneEnabled,
                                            role = Role.Button,
                                            interactionSource = doneSource,
                                            indication = null,
                                            onClick = control::stop,
                                        )
                                        .semantics {
                                            contentDescription = doneDesc
                                            if (!doneEnabled) disabled()
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_chat_check),
                                        null,
                                        Modifier.size(15.dp),
                                        tint = if (doneEnabled) colors.onPrimaryContainer else colors.onSurfaceVariant.copy(alpha = 0.45f),
                                    )
                                }
                            }
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (cancel) colors.error else if (control.preview.isNotBlank()) colors.onSurface else colors.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (control.holding) {
                            Text(
                                text = strings.get(if (cancel) R.string.voice_hold_cancel else R.string.voice_hold_release),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (cancel) colors.error else colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GeminiHoldOverlay(control: Dictation) {
    val colors = MaterialTheme.colorScheme
    val strings = uiStrings()
    val isDark = colors.surface.luminance() < 0.5f
    val cancel = control.cancelling
    val tone by animateColorAsState(if (cancel) colors.error else colors.primary, tween(120))
    val secondaryTone by animateColorAsState(if (cancel) colors.error.copy(alpha = 0.72f) else colors.tertiary, tween(120))
    val hint = strings.get(if (cancel) R.string.voice_hold_cancel else R.string.voice_hold_release)
    val started = remember { SystemClock.elapsedRealtime() }
    var seconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(control) {
        while (control.holding) {
            delay(1000)
            seconds = (SystemClock.elapsedRealtime() - started) / 1000
        }
    }
    val bottomScrim = Brush.verticalGradient(
        0f to Color.Transparent,
        0.52f to colors.scrim.copy(alpha = if (isDark) 0.16f else 0.10f),
        1f to colors.scrim.copy(alpha = if (isDark) 0.44f else 0.28f),
    )
    val borderBrush = geminiAccentBrush(active = !cancel, alert = cancel, alpha = if (isDark) 0.85f else 0.70f)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bottomScrim)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .safeDrawingPadding()
            .imePadding()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .padding(bottom = 62.dp),
            shape = thetaShape(Corner.DOCK),
            color = if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLowest,
            border = BorderStroke(1.25.dp, borderBrush),
            shadowElevation = 10.dp,
            tonalElevation = 4.dp,
        ) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                GeminiLuminousHaloBar(active = !cancel, alert = cancel)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .background(
                                    if (cancel) colors.errorContainer else colors.primaryContainer,
                                    CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_voice_mic),
                                null,
                                Modifier.size(15.dp),
                                tint = if (cancel) colors.onErrorContainer else colors.onPrimaryContainer,
                            )
                        }
                        Text(
                            text = DateUtils.formatElapsedTime(seconds),
                            color = tone,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                    GeminiVoiceWave(
                        primaryTint = tone,
                        secondaryTint = secondaryTone,
                        active = true,
                        paused = cancel,
                        bars = 17,
                        modifier = Modifier.width(156.dp).height(34.dp),
                    )
                    Text(
                        text = control.preview.takeLast(140).ifBlank { strings.get(R.string.voice_listening) },
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        color = colors.onSurface,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        shape = CircleShape,
                        color = if (cancel) colors.errorContainer else colors.surfaceContainerHigh,
                    ) {
                        Text(
                            text = hint,
                            color = if (cancel) colors.onErrorContainer else colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Organic tapered listening wave animation inspired by Gemini, not an audio level meter. */
@Composable
internal fun GeminiVoiceWave(
    primaryTint: Color,
    secondaryTint: Color,
    active: Boolean,
    paused: Boolean,
    bars: Int = 15,
    modifier: Modifier = Modifier,
) {
    val motionScale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    val animate = active && !paused && motionScale > 0f
    val phase = if (animate) {
        val value by rememberInfiniteTransition().animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
        )
        value
    } else 0f
    Canvas(modifier) {
        val count = bars.coerceAtLeast(3)
        val stroke = (size.width / (count * 2.15f)).coerceIn(2.2.dp.toPx(), 4.dp.toPx())
        val mid = (count - 1) / 2f
        repeat(count) { i ->
            val x = size.width * (i + 0.5f) / count.toFloat()
            val normalizedDist = if (mid <= 0f) 0f else kotlin.math.abs(i - mid) / mid
            val envelope = 0.42f + 0.58f * cos(normalizedDist * (PI / 2.0)).toFloat()
            val halfHeight = when {
                paused -> 1.5.dp.toPx()
                !active -> size.height * (0.12f + 0.08f * envelope)
                else -> {
                    val harmonic = 0.55f + 0.28f * sin(phase + i * 0.72f) + 0.17f * sin(phase * 2f - i * 0.45f)
                    (size.height * 0.46f * envelope * harmonic).coerceAtLeast(2.dp.toPx())
                }
            }
            val barColor = if (i % 3 == 1) secondaryTint else primaryTint
            drawLine(
                color = barColor,
                start = Offset(x, center.y - halfHeight),
                end = Offset(x, center.y + halfHeight),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}
