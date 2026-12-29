package io.github.bytejuno.thetacore.screen

import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicLong

internal data class ScreenScrollEvent(
    val sequence: Long,
    val windowId: Int,
    val packageName: String,
    val dx: Int,
    val dy: Int,
)

/** One counter and the last scroll delta per display. Never keep UI text, views or screenshots. */
internal class ScreenActivity {
    private val changes = AtomicLong()
    @Volatile private var lastScroll: ScreenScrollEvent? = null
    fun changed() { changes.incrementAndGet() }
    fun scrolled(windowId: Int, pkg: String, dx: Int, dy: Int) {
        lastScroll = ScreenScrollEvent(changes.incrementAndGet(), windowId, pkg, dx, dy)
    }
    fun scrollSince(sequence: Long) = lastScroll?.takeIf { it.sequence > sequence }
    fun sequence(): Long = changes.get()

    // Wait for the first event, then for a quiet interval. Bound continuously animating screens.
    suspend fun awaitQuiet(
        start: Long,
        initialMs: Long,
        limitMs: Long,
        quietMs: Long,
    ) {
        var elapsed = initialMs.coerceIn(0L, limitMs)
        delay(elapsed)
        var last = sequence()
        val firstDeadline = minOf(limitMs, maxOf(initialMs, 180L))
        while (last == start && elapsed < firstDeadline) {
            val step = minOf(20L, firstDeadline - elapsed)
            delay(step)
            elapsed += step
            last = sequence()
        }
        while (elapsed < limitMs) {
            val step = minOf(quietMs, limitMs - elapsed)
            delay(step)
            elapsed += step
            val next = sequence()
            if (next == last) return
            last = next
        }
    }
}
