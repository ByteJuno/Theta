package io.github.bytejuno.thetacore

import java.util.Locale

internal const val TRADITIONAL_CHINESE = "zh-Hant"

internal fun hostLanguageTag(locale: Locale): String {
    if (locale.language != "zh") return locale.language
    val traditional = locale.script == "Hant" ||
        (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))
    return if (traditional) TRADITIONAL_CHINESE else "zh"
}
