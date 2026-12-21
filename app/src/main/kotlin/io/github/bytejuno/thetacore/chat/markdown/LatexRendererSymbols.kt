package io.github.bytejuno.thetacore.chat.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast

internal const val LATEX_FONT_ROMAN = "roman"
internal const val LATEX_FONT_BOLD = "bold"
private const val LATEX_ROOT_GLYPH = "√"
private const val LATEX_CLIPBOARD_LABEL = "LaTeX"
private const val LATEX_ACCENT_DEFAULT = "·"
internal val LATEX_ACCENT_GLYPHS = mapOf(
    "hat" to "^",
    "bar" to "¯",
    "vec" to "→",
    "tilde" to "~",
    "dot" to "·",
)
internal val LATEX_ENVIRONMENT_DELIMITERS = mapOf(
    "pmatrix" to ("(" to ")"),
    "bmatrix" to ("[" to "]"),
    "vmatrix" to ("|" to "|"),
    "cases" to ("{" to ""),
)

internal fun latexRootGlyph() = LATEX_ROOT_GLYPH
internal fun latexAccentDefault() = LATEX_ACCENT_DEFAULT

internal fun Context.copyLatex(source: String, toastMessage: String) {
    getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(LATEX_CLIPBOARD_LABEL, source))
    Toast.makeText(this, toastMessage, Toast.LENGTH_SHORT).show()
}
