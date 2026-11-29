package io.github.bytejuno.thetacore.mcp

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun Context.openMcpLogin(url: String) {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
}

class McpOAuthCallbackActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (intent.action != Intent.ACTION_VIEW || uri == null || !uri.isHierarchical ||
            uri.scheme != "thetacore-oauth" || uri.encodedAuthority != "mcp" || uri.encodedPath != "/callback" ||
            uri.fragment != null || uri.toString().length > 16384) {
            finish()
            return
        }
        lifecycleScope.launch {
            val message = try {
                val state = uri.getQueryParameters("state").single()
                val code = uri.getQueryParameters("code")
                val issuer = uri.getQueryParameters("iss")
                require(code.size <= 1 && issuer.size <= 1)
                (application as ThetaApplication).mcp.finishLogin(state,
                    code.singleOrNull()?.takeIf { "error" !in uri.queryParameterNames }, issuer.singleOrNull())
                R.string.mcp_oauth_connected
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                R.string.mcp_oauth_failed
            }
            Toast.makeText(this@McpOAuthCallbackActivity, message, Toast.LENGTH_LONG).show()
            finish()
        }
    }
}
