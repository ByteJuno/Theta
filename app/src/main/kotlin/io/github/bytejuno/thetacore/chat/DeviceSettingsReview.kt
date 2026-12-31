package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.utility.screenTimeoutSeconds
import kotlinx.serialization.json.*

internal fun deviceSettingsReview(raw: String, strings: UiStrings): String? {
    val args = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
    val action = (args["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    if (action == "brightness" && args.size == 2) {
        val percent = (args["percent"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..100 }
            ?: return null
        return strings.get(R.string.device_settings_manual, percent)
    }
    if (action == "screen_timeout") {
        return strings.get(R.string.device_settings_timeout, screenTimeoutSeconds(args) ?: return null)
    }
    if (args.size != 1) return null
    return strings.get(when (action) {
        "auto_brightness" -> R.string.device_settings_adaptive
        "hotspot_on" -> R.string.device_settings_start
        "hotspot_off" -> R.string.device_settings_stop
        "show_alarms" -> R.string.device_settings_alarms
        "show_timers" -> R.string.device_settings_timers
        "show_display" -> R.string.device_settings_display
        "show_network" -> R.string.device_settings_network
        "show_bluetooth" -> R.string.device_settings_bluetooth
        "show_internet" -> R.string.device_settings_internet
        else -> return null
    })
}
