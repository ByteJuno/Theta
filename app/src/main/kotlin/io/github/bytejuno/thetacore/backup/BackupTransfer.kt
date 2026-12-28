package io.github.bytejuno.thetacore.backup

import android.content.Context
import android.net.Uri
import java.io.File

internal class BackupTransfer(private val context: Context) {
    private val engine get() = AndroidBackup.engine(context)
    private fun temporary(prefix: String): File {
        val root = AndroidBackup.temporaryRoot(context).apply { mkdirs() }
        return File.createTempFile(prefix, ".zip", root)
    }
    fun export(uri: Uri, selected: Set<BackupSection>): BackupPreview {
        val archive = temporary("export-")
        try {
            val preview = engine.export(archive, selected)
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { output ->
                archive.inputStream().use { it.copyTo(output) }
            }
            return preview
        } finally { archive.delete() }
    }
    fun inspect(uri: Uri): Pair<File, BackupPreview> {
        val archive = temporary("picked-")
        try {
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                archive.outputStream().use { output ->
                    try { BackupEngine.boundedCopy(input, output, BackupLimits().maxArchiveBytes()) }
                    catch (_: IllegalArgumentException) { throw BackupLimitException(BackupLimit.TOTAL_SIZE) }
                }
            }
            return archive to engine.inspect(archive)
        } catch (error: Throwable) { archive.delete(); throw error }
    }
    suspend fun restore(archive: File, selected: Set<BackupSection>) {
        // Revalidate the exact private copy shown by the preview, then hand it to the cold owner.
        require(engine.inspect(archive).sections.containsAll(selected))
        try {
            io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(context).setRecoverySuspended(true)
            io.github.bytejuno.thetacore.remote.RemoteControlRuntime.get(context).setRecoverySuspended(true)
            io.github.bytejuno.thetacore.terminal.TerminalRuntime.get(context).setRecoverySuspended(true)
            io.github.bytejuno.thetacore.terminal.TerminalRuntime.get(context).executor.stopAllConsoleSessions()
            BackupRestart.request(context, archive, selected)
        } catch (error: Throwable) {
            val safeMode = (context.applicationContext as io.github.bytejuno.thetacore.ThetaApplication).crashRecovery.policy.skipCode
            io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(context).setRecoverySuspended(safeMode)
            io.github.bytejuno.thetacore.remote.RemoteControlRuntime.get(context).setRecoverySuspended(safeMode)
            io.github.bytejuno.thetacore.terminal.TerminalRuntime.get(context).setRecoverySuspended(safeMode)
            throw error
        }
    }
}
