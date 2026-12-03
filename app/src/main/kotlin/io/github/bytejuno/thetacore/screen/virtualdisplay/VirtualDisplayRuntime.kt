package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.content.Context
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class VirtualDisplayRuntime private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = VirtualDisplayPreferences(context.noBackupFilesDir.toPath())
    private val enabled = MutableStateFlow(store.read())
    val preference = enabled.asStateFlow()
    val session = VirtualDisplaySession(RootVirtualDisplayTransport(context), scope = scope)
    suspend fun setPreferred(value: Boolean) = withContext(Dispatchers.IO) {
        store.write(value)
        enabled.value = value
        if (!value) { session.requestStop(); session.stop() }
    }
    fun route() = VirtualDisplayRoute({ preference.value }, session,
        collect = { id, n -> ThetaAccessibilityService.connected?.collectCompactTree(n, displayId = id) },
        component = { context.packageManager.getLaunchIntentForPackage(it)?.component?.flattenToString() })

    companion object {
        @Volatile private var instance: VirtualDisplayRuntime? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: VirtualDisplayRuntime(context.applicationContext).also { instance = it }
        }
        fun finish(runId: String?) { if (runId != null) instance?.session?.requestStop(runId) }
    }
}
