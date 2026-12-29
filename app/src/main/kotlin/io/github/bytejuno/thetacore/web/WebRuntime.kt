package io.github.bytejuno.thetacore.web

import android.content.Context
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.androidSecretCipher

internal object WebRuntime {
    fun settings(context: Context) = WebSearchSettingsStore(context.noBackupFilesDir,
        androidSecretCipher("theta.web.credentials.v1", "theta-web-credentials-v1", allowKeyRecovery = true))
    fun tools(context: Context, http: WebHttp = WebHttp()): List<io.github.bytejuno.thetacore.sdk.Tool> {
        val app = context.applicationContext
        fun message(rateLimitText: Int): (WebError) -> String = { app.getString(when (it) {
            WebError.ADDRESS -> R.string.web_address_error
            WebError.DOWNLOAD -> R.string.web_size_error
            WebError.RESPONSE -> R.string.web_response_error
            WebError.RATE_LIMITED -> rateLimitText
            WebError.NETWORK -> R.string.web_network_error
            WebError.SETTINGS -> R.string.web_settings_error
            WebError.INPUT -> R.string.web_input_error
        }) }
        return listOf(
            WebFetchTool(http, settings(app), message(R.string.web_fetch_rate_limited_error)),
            WebSearchTool(http, settings(app), message(R.string.web_rate_limited_error)),
        )
    }
}
