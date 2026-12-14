package io.github.bytejuno.thetacore.agent.protocol

/** Independent of model tokens/windows and reference-only history storage limits.
 * Reserve raw reads plus twelve bytes per base64 character for simultaneous encoder buffers,
 * UTF-16 base64/data URLs, JSON builder growth + final String, and the transport UTF-8 copy.
 * The 64 MiB ceiling leaves headroom in a 256 MiB heap for history, UI and other runtime state.
 * This is a conservative allocation bound, not a guarantee about total process free memory.
 */
internal data class ImagePayloadUsage(
    val count: Int,
    val rawBytes: Long,
    val peakBytes: Long,
    val admits: Boolean,
)

internal object ImagePayloadBudget {
    const val MAX_PEAK_BYTES = 64L * 1024 * 1024

    fun peakBytesFor(rawBytes: Long): Long? {
        if (rawBytes <= 0L || rawBytes > MAX_PEAK_BYTES) return null
        val base64 = ((rawBytes + 2L) / 3L) * 4L
        return rawBytes + base64 * 12L + 1024L
    }

    fun admits(media: Sequence<ContentPart.Media>): Boolean {
        var remaining = MAX_PEAK_BYTES
        for (part in media) {
            val peak = peakBytesFor(part.blob.sizeBytes) ?: return false
            if (peak > remaining) return false
            remaining -= peak
        }
        return true
    }

    fun measure(media: Sequence<ContentPart.Media>): ImagePayloadUsage {
        var count = 0
        var rawTotal = 0L
        var peakTotal = 0L
        var remaining = MAX_PEAK_BYTES
        var admits = true
        for (part in media) {
            count++
            val raw = part.blob.sizeBytes
            if (raw > 0L) rawTotal = rawTotal.coerceAtMost(Long.MAX_VALUE - raw) + raw
            val peak = peakBytesFor(raw)
            if (peak == null) {
                admits = false
                peakTotal = maxOf(peakTotal, MAX_PEAK_BYTES + 1L)
                remaining = 0L
                continue
            }
            peakTotal = peakTotal.coerceAtMost(Long.MAX_VALUE - peak) + peak
            if (peak > remaining) {
                admits = false
                remaining = 0L
            } else {
                remaining -= peak
            }
        }
        return ImagePayloadUsage(count, rawTotal, peakTotal, admits)
    }

    fun admitsMessages(messages: List<Message>): Boolean = admits(messages.asSequence()
        .flatMap { it.mediaParts().asSequence() })

    fun measureMessages(messages: List<Message>): ImagePayloadUsage = measure(messages.asSequence()
        .flatMap { it.mediaParts().asSequence() })
}
