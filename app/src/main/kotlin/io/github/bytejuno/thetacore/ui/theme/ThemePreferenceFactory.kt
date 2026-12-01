package io.github.bytejuno.thetacore.ui.theme

import android.content.Context

/** New installations use the brand palette; explicit legacy choices survive migration. */
internal fun themePreferenceStore(context: Context): ThemePreferenceStore {
    val app = context.applicationContext
    val legacy = runCatching { app.getSharedPreferences(APPEARANCE_STORE, Context.MODE_PRIVATE)
        .getBoolean(DYNAMIC_KEY, false) }.getOrDefault(false)
    return ThemePreferenceStore(app.noBackupFilesDir, legacy)
}
