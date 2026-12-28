package io.github.bytejuno.thetacore.backup

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.*
import kotlin.math.roundToInt

// A process-lifetime OS lock prevents any host database/DataStore owner from starting during
// replacement. The helper never initializes plugins, workers, remote control or the database.
internal object BackupRestart {
    private const val PROCESS = ":backup_restore"
    private const val PID = "backup_parent_pid"
    private var channel: FileChannel? = null
    private var lease: FileLock? = null
    private var helperChannel: FileChannel? = null
    private var helperLease: FileLock? = null
    fun isRestoreProcess() = Application.getProcessName().endsWith(PROCESS)

    fun beforeHostStart(context: Context) {
        acquireHelper(context)
        acquire(context)
        helperLease?.release(); helperChannel?.close(); helperLease = null; helperChannel = null
        val root = AndroidBackup.temporaryRoot(context)
        if (File(root, "request").exists() || File(root, "restore-journal").exists()) perform(context)
        applyRestoredLanguage(context)
    }

    fun request(context: Context, input: File, sections: Set<BackupSection>) {
        require(sections.isNotEmpty())
        val root = AndroidBackup.temporaryRoot(context).apply { mkdirs() }
        val pending = File(root, "restore.zip")
        input.copyTo(pending, overwrite = true)
        FileChannel.open(pending.toPath(), WRITE).use { it.force(true) }
        val request = File(root, "request.tmp")
        request.writeText(sections.sortedBy { it.ordinal }.joinToString("\n") { it.name })
        FileChannel.open(request.toPath(), WRITE).use { it.force(true) }
        Files.move(request.toPath(), File(root, "request").toPath(), ATOMIC_MOVE)
        try {
            context.startActivity(Intent(context, BackupRestoreActivity::class.java)
                .putExtra(PID, Process.myPid()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (error: Throwable) {
            File(root, "request").delete(); pending.delete(); throw error
        }
    }

    private fun acquire(context: Context) {
        val root = AndroidBackup.temporaryRoot(context).apply { mkdirs() }
        BackupEngine.checkParents(root.toPath())
        channel = FileChannel.open(File(root, "host.lock").toPath(), CREATE, WRITE)
        lease = requireNotNull(channel).lock()
    }

    private fun acquireHelper(context: Context) {
        val root = AndroidBackup.temporaryRoot(context).apply { mkdirs() }
        BackupEngine.checkParents(root.toPath())
        helperChannel = FileChannel.open(File(root, "restore-helper.lock").toPath(), CREATE, WRITE)
        helperLease = requireNotNull(helperChannel).lock()
    }

    fun restoreInHelper(activity: Activity) {
        val parentPid = activity.intent.getIntExtra(PID, -1)
        // Only the non-exported helper accepts this PID, and Process.killProcess is UID constrained.
        require(parentPid > 0 && parentPid != Process.myPid())
        acquireHelper(activity)
        try {
            Process.killProcess(parentPid)
            acquire(activity)
            perform(activity)
        } finally {
            lease?.release(); channel?.close(); lease = null; channel = null
            helperLease?.release(); helperChannel?.close(); helperLease = null; helperChannel = null
        }
        activity.startActivity(Intent(activity, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        activity.finish()
        Process.killProcess(Process.myPid())
    }

    private fun perform(context: Context) {
        val root = AndroidBackup.temporaryRoot(context)
        val request = File(root, "request")
        val input = File(root, "restore.zip")
        val engine = AndroidBackup.engine(context)
        // Failure to recover must stop host initialization and retain the journal/originals.
        engine.recoverInterruptedRestore()
        if (!request.exists()) return
        val result = try {
            require(request.length() <= 256)
            val selected = request.readLines().map { BackupSection.valueOf(it) }.toSet()
            engine.restore(input, selected)
            R.string.backup_restored
        } catch (_: Exception) {
            check(!File(root, "restore-journal").exists()) { "Backup recovery requires retry before host startup" }
            R.string.backup_failed
        }
        File(root, "result").writeText(result.toString())
        request.delete(); input.delete()
        root.listFiles()?.filter { it.name.startsWith("picked-") || it.name.startsWith("export-") }
            ?.forEach { it.delete() }
    }

    fun consumeResult(context: Context): Int? {
        val file = File(AndroidBackup.temporaryRoot(context), "result")
        if (!file.isFile) return null
        val result = file.readText().toIntOrNull(); file.delete()
        return result?.takeIf { it == R.string.backup_restored || it == R.string.backup_failed }
    }
}

class BackupRestoreActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = restoreStatusView(this)
        setContentView(status)
        Thread {
            try { BackupRestart.restoreInHelper(this) }
            catch (_: Exception) { runOnUiThread {
                status.findViewById<ProgressBar>(android.R.id.progress).visibility = View.GONE
                status.findViewById<TextView>(android.R.id.message).setText(R.string.backup_recovery_blocked)
            } }
        }.start()
    }
}

// The isolated restore process must not open theme preferences or the host database.
internal fun restoreStatusView(context: Context): ScrollView = ScrollView(context).apply {
    val inset = (24 * resources.displayMetrics.density).roundToInt()
    isFillViewport = true
    setPadding(inset, inset, inset, inset)
    setOnApplyWindowInsetsListener { view, insets ->
        val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        view.setPadding(inset + safe.left, inset + safe.top, inset + safe.right, inset + safe.bottom)
        insets
    }
    addView(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(ProgressBar(context).apply { id = android.R.id.progress })
        addView(TextView(context).apply {
            id = android.R.id.message
            maxWidth = (520 * resources.displayMetrics.density).roundToInt()
            gravity = Gravity.CENTER
            textSize = 16f
            setPadding(0, inset / 2, 0, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setText(R.string.backup_restoring)
        })
    })
}
