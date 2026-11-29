package io.github.bytejuno.thetacore

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class LocalePackPreference(context: Context) {
    private val store = context.getSharedPreferences("locale_pack", Context.MODE_PRIVATE)
    var selected by mutableStateOf(store.getString("selected", null))
        private set

    suspend fun select(key: String?) {
        val saved = withContext(Dispatchers.IO) { store.edit().putString("selected", key).commit() }
        if (!saved) throw IOException("Cannot persist language pack selection")
        selected = key
    }

    suspend fun revoke(id: String) {
        if (selected?.substringBefore('/') == id) select(null)
    }
}
