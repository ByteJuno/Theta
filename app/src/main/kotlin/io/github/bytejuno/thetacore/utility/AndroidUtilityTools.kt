package io.github.bytejuno.thetacore.utility

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.bytejuno.thetacore.sdk.Tool

internal fun androidUtilityTools(context: Context): List<Tool> {
    val app = context.applicationContext
    val backend = object : UtilityBackend {
        private val clipboard get() = checkNotNull(app.getSystemService(ClipboardManager::class.java))

        override fun readText(): String? {
            val clip = clipboard.primaryClip ?: return null
            // Read literal text only. Coercion can open content URIs or serialize intents.
            return (0 until clip.itemCount).firstNotNullOfOrNull { clip.getItemAt(it).text }?.toString()
        }

        override fun writeText(text: String, label: String?) {
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        }

        override fun openUrl(url: String) {
            app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url).normalizeScheme())
                .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    return utilityTools(backend, app::getString) + androidDeviceTools(app)
}
