package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.view.Display
import io.github.bytejuno.thetacore.ThetaApplication
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex

/** Captures identity before cancellation clears the display state. Stale controls do nothing. */
internal class VirtualDisplayTakeover(
    private val session: VirtualDisplaySession,
    private val currentRun: () -> String?,
    private val cancel: (String) -> Unit,
    private val launchOnMain: (String) -> Boolean,
) {
    private val gate = Mutex()
    suspend fun act(expected: VirtualDisplayState, takeover: Boolean): Boolean {
        if (!gate.tryLock()) return false
        try {
            val run = expected.runId ?: return false
            val execution = expected.executionId
            if (session.state.value != expected || expected.closing) return false
            if (execution == null && takeover) return false
            if (execution != null && currentRun() != execution) return false
            val target = expected.activePackageName
            return withContext(NonCancellable) {
                if (!takeover) {
                    if (!session.stopFromUser(expected)) return@withContext false
                    if (execution != null) cancel(execution)
                    session.stop(run)
                    return@withContext true
                }
                if (!session.claimUserTakeover(expected)) return@withContext false
                if (execution != null) cancel(execution)
                val outcome = session.finishUserTakeover(expected) ?: return@withContext false
                if (outcome.moved) return@withContext true
                if (outcome.unknown) return@withContext false
                if (target == null || (currentRun() != null && currentRun() != execution) || session.state.value.displayId != null) return@withContext false
                launchOnMain(target)
            }
        } finally { gate.unlock() }
    }
}

internal fun virtualDisplayTakeover(context: Context, session: VirtualDisplaySession): VirtualDisplayTakeover {
    val host = context.applicationContext as ThetaApplication
    return VirtualDisplayTakeover(session, { host.chat.activeExecutionId(session.state.value.executionId) }, { host.chat.stop(it) }) { pkg ->
        runCatching {
            val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(pkg))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
        }.isSuccess
    }
}
