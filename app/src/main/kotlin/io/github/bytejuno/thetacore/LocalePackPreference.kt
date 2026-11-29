package io.github.bytejuno.thetacore

import android.content.Context

internal class LocalePackPreference(context: Context) {
    private val store = context.getSharedPreferences("locale_pack", Context.MODE_PRIVATE)
    var selected: String?
        get() = store.getString("selected", null)
        set(value) { store.edit().putString("selected", value).apply() }
}
