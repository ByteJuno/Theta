package io.github.bytejuno.thetacore.hook

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import java.security.MessageDigest

/**
 * Receives lightweight runtime status reports from [ThetaHookModule] inside hooked processes.
 * Authenticated via a host-generated random token synced through LSPosed remote preferences.
 */
class HookRuntimeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != HOOK_RUNTIME_METHOD_REPORT || extras == null) return null
        val ctx = context ?: return null
        return runCatching {
            val supplied = extras.getString("token").orEmpty()
            val payload = extras.getString("payload").orEmpty()
            if (supplied.isBlank() || payload.isBlank() || payload.length > HOOK_RUNTIME_MAX_JSON_BYTES) {
                return null
            }
            val expected = ctx.getSharedPreferences(HOOK_RUNTIME_TOKEN_PREF, Context.MODE_PRIVATE)
                .getString(HOOK_RUNTIME_TOKEN_VALUE_KEY, null)
                .orEmpty()
            if (expected.isBlank() || !MessageDigest.isEqual(expected.toByteArray(), supplied.toByteArray())) {
                return null
            }
            val report = HookRuntimeReport.fromJson(payload) ?: return null
            HookHost.onRuntimeReportReceived(report, ctx.applicationContext)
            Bundle().apply { putBoolean("ok", true) }
        }.getOrNull()
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
