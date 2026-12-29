package io.github.bytejuno.thetacore.voice

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.service.voice.VoiceInteractionService
import io.github.bytejuno.thetacore.entry.ThetaVoiceInteractionService
import android.content.Intent
import android.net.Uri
import android.provider.Settings

internal fun defaultAssistantSettingsIntents(context: Context): List<Intent> = listOf(
    Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
    Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
)

/** A null result means this ROM did not expose a reliable assistant status. */
internal fun assistantSelected(context: Context): Boolean? {
    val held = runCatching {
        context.getSystemService(RoleManager::class.java)
            ?.takeIf { it.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }
            ?.isRoleHeld(RoleManager.ROLE_ASSISTANT)
    }.getOrNull()
    return held ?: runCatching {
        VoiceInteractionService.isActiveService(context, ComponentName(context, ThetaVoiceInteractionService::class.java))
    }.getOrNull()
}

internal fun assistantRoleRequest(context: Context): Intent? = runCatching {
    val roles = context.getSystemService(RoleManager::class.java) ?: return null
    if (!roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) || roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) return null
    roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
}.getOrNull()

/** Only a launch failure falls back to settings. Cancelling a role dialog ends the interaction. */
internal fun requestAssistantOrSettings(
    context: Context,
    role: Intent?,
    request: (Intent) -> Unit,
    settings: (Intent) -> Unit = context::startActivity,
): Boolean {
    if (role != null && runCatching { request(role) }.isSuccess) return true
    return openDefaultAssistantSettings(context, settings)
}
