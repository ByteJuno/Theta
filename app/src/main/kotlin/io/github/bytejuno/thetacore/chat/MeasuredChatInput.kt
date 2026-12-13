package io.github.bytejuno.thetacore.chat

internal data class MeasuredChatInput(val input: Long, val window: Long) {
    val percent: Int get() = (input.toDouble() * 100 / window).toInt()
}

internal fun measuredChatInput(input: Long?, window: Long?, showingOlder: Boolean): MeasuredChatInput? {
    if (showingOlder || input == null || input < 0 || window == null || window <= 0) return null
    return MeasuredChatInput(input, window)
}
