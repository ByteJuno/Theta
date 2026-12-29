package io.github.bytejuno.thetacore.personal

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.PowerManager
import android.view.Display
import kotlinx.serialization.json.*

private fun <T> serviceValue(block: () -> T?): T? = try {
    block()
} catch (_: RuntimeException) {
    // Vendor services can restrict individual properties. Keep missing fields unknown.
    null
}

internal fun readEnvironment(context: Context): JsonObject {
    val audio = serviceValue { context.getSystemService(AudioManager::class.java) }
    val displays = serviceValue { context.getSystemService(DisplayManager::class.java)?.displays }
    return environmentReport(
        interactive = serviceValue { context.getSystemService(PowerManager::class.java)?.isInteractive },
        locked = serviceValue { context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked },
        ringer = serviceValue { audio?.ringerMode },
        interruptions = serviceValue { context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter },
        outputs = serviceValue { audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.map { it.type } },
        displayCount = displays?.size,
        secondaryCount = serviceValue { displays?.count { it.displayId != Display.DEFAULT_DISPLAY } },
    )
}

internal fun environmentReport(
    interactive: Boolean?, locked: Boolean?, ringer: Int?, interruptions: Int?,
    outputs: List<Int>?, displayCount: Int?, secondaryCount: Int?,
): JsonObject {
    val fields = buildJsonObject {
        interactive?.let { put("interactive", it) }
        locked?.let { put("device_locked", it) }
        when (ringer) {
            AudioManager.RINGER_MODE_NORMAL -> put("ringer_mode", "normal")
            AudioManager.RINGER_MODE_SILENT -> put("ringer_mode", "silent")
            AudioManager.RINGER_MODE_VIBRATE -> put("ringer_mode", "vibrate")
        }
        when (interruptions) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> put("dnd_filter", "all")
            NotificationManager.INTERRUPTION_FILTER_NONE -> put("dnd_filter", "none")
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> put("dnd_filter", "alarms")
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> put("dnd_filter", "priority")
        }
        if (outputs != null) putJsonArray("available_audio_outputs") {
            outputs.map(::outputCategory).distinct().sorted().forEach { add(it) }
        }
        displayCount?.let { put("display_count", it) }
        secondaryCount?.let { put("secondary_display_count", it) }
    }
    return buildJsonObject {
        put("source", "android_environment")
        put("available", fields.isNotEmpty())
        fields.forEach { (key, value) -> put(key, value) }
    }
}

private fun outputCategory(type: Int): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "speaker"
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST -> "bluetooth"
    AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "usb"
    AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> "hdmi"
    else -> "other"
}
