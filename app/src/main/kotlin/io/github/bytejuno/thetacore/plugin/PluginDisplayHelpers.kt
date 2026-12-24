package io.github.bytejuno.thetacore.plugin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

internal fun formatCapabilitySummary(parts: List<String>): String = parts.joinToString(" · ")

internal fun formatSlashCommandLabel(name: String): String = "/$name"

internal fun pluginCapabilityOwnerKey(pluginId: String, extensionId: String): String = "$pluginId/$extensionId"

internal fun pluginCapabilityOwnerPrefix(pluginId: String): String = "$pluginId/"

internal fun joinDiagnosticsLines(lines: List<String>): String = lines.joinToString("\n")

internal fun copyDiagnosticsToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    cm?.setPrimaryClip(ClipData.newPlainText("theta-plugin-diagnostics", text))
}
