package io.github.bytejuno.thetacore.terminal

import io.github.bytejuno.thetacore.R

internal enum class ConsoleKey(val label: Int, val sequence: String) {
    ESC(R.string.console_esc, "\u001b"), TAB(R.string.console_tab, "\t"),
    LEFT(R.string.console_left, "\u001b[D"), UP(R.string.console_up, "\u001b[A"),
    DOWN(R.string.console_down, "\u001b[B"), RIGHT(R.string.console_right, "\u001b[C"),
}
