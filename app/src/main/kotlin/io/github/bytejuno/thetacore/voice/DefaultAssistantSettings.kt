package io.github.bytejuno.thetacore.voice

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

internal fun defaultAssistantSettingsIntents(context: Context): List<Intent> = listOf(
    Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
    Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
)
