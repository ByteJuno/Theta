package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.plugin.script.ScriptPluginManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Cold startup has no running callbacks to drain. Commit the same desired disabled state
 * before data inventory or code recovery/loading; clearing resumeAfterRollback prevents update
 * recovery from undoing that intent. Never acknowledge a failed state/preference write.
 * Failure aborts admission and leaves the journal available for the next restore attempt. */
internal suspend fun recoverMarketBeforeAdmission(
    revocations: MarketRevocations, files: File, states: PluginStateStore,
    data: PluginDataCatalog, revokeDataPreferences: suspend (String) -> Unit,
    disableHook: suspend (String) -> Unit = {},
    scripts: ScriptPluginManager? = null,
) = withContext(Dispatchers.IO) {
    revocations.recover { plugin ->
        when (plugin.type) {
            MarketPluginType.DATA -> {
                requireNoCodeOwnership(files, plugin.id)
                val state = PluginDataStateStore(files).read(plugin.id)
                if (state != null && state.version > 0 && !state.pendingDelete) {
                    revokeDataPreferences(plugin.id)
                    data.setEnabled(plugin.id, false)
                }
            }
            MarketPluginType.CODE -> {
                requireNoDataOwnership(files, plugin.id)
                val state = states.read(plugin.id)
                if (!state.pendingDelete) states.write(plugin.id,
                    state.copy(enabled = false, resumeAfterRollback = false))
            }
            MarketPluginType.HOOK -> disableHook(plugin.id)
            MarketPluginType.SCRIPT -> {
                val manager = scripts ?: throw PluginPackageException("Script manager unavailable during market recovery")
                manager.setPackageEnabled(plugin.id, false)
            }
        }
    }
}
