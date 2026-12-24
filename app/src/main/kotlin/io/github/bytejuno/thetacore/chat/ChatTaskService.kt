package io.github.bytejuno.thetacore.chat

import android.Manifest
import android.app.Notification
import io.github.bytejuno.thetacore.notification.TaskChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import io.github.bytejuno.thetacore.overlay.floatingTaskIntent
import io.github.bytejuno.thetacore.overlay.primaryDisplayOptions
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val TASK_CHANNEL = TaskChannel.RUNNING.id
private val WAITING_CHANNEL = TaskChannel.ATTENTION.id
private const val TASK_NOTIFICATION = 8301
private const val WAITING_NOTIFICATION = 8302
private const val BRAND_COLOR = 0xFF2554C7.toInt()
internal const val EXECUTION_ID = "execution_id"

internal class AndroidChatTaskPresence(
    private val context: Context,
    private val onLiveUpdate: (String?) -> Unit = {},
    private val onResult: (String, String, ChatState, Int, Boolean) -> Unit = { _, _, _, _, _ -> },
    private val output: (io.github.bytejuno.thetacore.sdk.TaskProgress?) -> Unit,
) : ChatTaskPresence {
    private data class RunningTask(val progress: ChatTaskProgress, val startedAtEpochMs: Long)
    private val gate = Mutex()
    private val runningTasks = linkedMapOf<String, RunningTask>()
    private val liveWaiting = linkedMapOf<String, ChatTaskProgress>()
    private var finishedWaiting: Pair<String, ChatTaskProgress>? = null
    private var executionId: String? = null
    private var progress: ChatTaskProgress? = null
    private var startedAtEpochMs: Long = 0L
    private var suppressLiveUpdate: Boolean = false
    private var service: ChatTaskService? = null
    private var ready: CompletableDeferred<Unit>? = null
    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var verification: Job? = null
    private var promotedToken: String? = null
    private var fallbackToken: String? = null

    private fun releasePromotion() {
        verification?.cancel()
        verification = null
        if (promotedToken == null) return
        promotedToken = null
        onLiveUpdate(null)
    }

    /** In-app progress replaces both top surfaces. Retry promotion on the next background entry. */
    fun setSuppressLiveUpdate(suppress: Boolean) {
        if (suppressLiveUpdate == suppress) return
        suppressLiveUpdate = suppress
        fallbackToken = null
        val current = service ?: return
        val token = executionId ?: return
        val activeProgress = progress ?: return
        if (activeProgress == ChatTaskProgress.Approval || activeProgress == ChatTaskProgress.Recovery) return
        // A lifecycle callback must not abort an admitted foreground service.
        runCatching { showActive(current, token, activeProgress) }
            .onFailure { releasePromotion() }
    }

    override suspend fun update(executionId: String, progress: ChatTaskProgress) = withContext(Dispatchers.Main.immediate) { gate.withLock {
        val isWaiting = progress == ChatTaskProgress.Approval || progress == ChatTaskProgress.Recovery
        if (isWaiting) {
            val wasRunning = runningTasks.remove(executionId) != null
            val previousWaiting = liveWaiting[executionId]
            if (!wasRunning && previousWaiting == progress) return@withLock
            liveWaiting[executionId] = progress
        } else {
            val hadWaiting = liveWaiting.remove(executionId) != null || finishedWaiting != null
            finishedWaiting = null
            val existing = runningTasks[executionId]
            if (!hadWaiting && existing?.progress == progress && service != null) {
                return@withLock
            }
            runningTasks[executionId] = RunningTask(progress, existing?.startedAtEpochMs ?: System.currentTimeMillis())
        }
        channels()
        try {
            reconcilePresence(preferredExecutionId = executionId.takeUnless { isWaiting })
        } catch (error: Exception) {
            if (!isWaiting) runningTasks.remove(executionId)
            if (runningTasks.isEmpty()) {
                this@AndroidChatTaskPresence.executionId = null
                this@AndroidChatTaskPresence.progress = null
                startedAtEpochMs = 0L
                ready?.cancel()
                ready = null
                stopService()
            }
            if (error is CancellationException) throw error
            throw ChatTaskPresenceException(error)
        }
    } }

    override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) = withContext(Dispatchers.Main.immediate) { gate.withLock {
        val removedRunning = runningTasks.remove(executionId) != null
        val removedWaiting = liveWaiting.remove(executionId) != null
        val hadFinished = finishedWaiting != null
        if (waiting != null) finishedWaiting = executionId to waiting
        else if (finishedWaiting?.first == executionId || (!removedRunning && !removedWaiting && this@AndroidChatTaskPresence.executionId == executionId)) {
            finishedWaiting = null
        }
        if (!removedRunning && !removedWaiting && !hadFinished && waiting == null && this@AndroidChatTaskPresence.executionId != executionId) return@withLock
        channels()
        runCatching { reconcilePresence(preferredExecutionId = null) }
            .onFailure {
                if (runningTasks.isEmpty()) {
                    this@AndroidChatTaskPresence.executionId = null
                    this@AndroidChatTaskPresence.progress = null
                    startedAtEpochMs = 0L
                    ready?.cancel()
                    ready = null
                    stopService()
                }
            }
    } }

    private suspend fun reconcilePresence(preferredExecutionId: String?) {
        val waitingEntry = liveWaiting.entries.lastOrNull()?.let { it.key to it.value } ?: finishedWaiting
        if (waitingEntry != null) attention(waitingEntry.second)
        else notifications.cancel(WAITING_NOTIFICATION)

        val activeEntry = preferredExecutionId?.let { id -> runningTasks[id]?.let { id to it } }
            ?: this.executionId?.let { id -> runningTasks[id]?.let { id to it } }
            ?: runningTasks.entries.lastOrNull()?.let { it.key to it.value }

        if (activeEntry == null) {
            this.executionId = null
            this.progress = null
            this.startedAtEpochMs = 0L
            ready?.cancel()
            ready = null
            stopService()
            output(waitingEntry?.let { it.second.outputTask(it.first) })
            return
        }
        val (activeId, activeTask) = activeEntry
        val switched = this.executionId != activeId
        this.executionId = activeId
        this.progress = activeTask.progress
        this.startedAtEpochMs = activeTask.startedAtEpochMs
        if (switched) fallbackToken = null
        val current = service
        if (current != null) {
            showActive(current, activeId, activeTask.progress)
        } else {
            val acknowledgement = CompletableDeferred<Unit>()
            ready = acknowledgement
            context.startForegroundService(Intent(context, ChatTaskService::class.java).putExtra(EXECUTION_ID, activeId))
            withTimeout(5_000) { acknowledgement.await() }
        }
        output(activeTask.progress.outputTask(activeId))
    }

    fun attach(candidate: ChatTaskService, token: String?): Boolean {
        val current = progress
        if (token == null || token != executionId || current == null ||
            current == ChatTaskProgress.Approval || current == ChatTaskProgress.Recovery) return false
        try {
            showActive(candidate, token, current)
            service = candidate
            ready?.complete(Unit)
            ready = null
            return true
        } catch (error: Exception) {
            releasePromotion()
            ready?.completeExceptionally(error)
            return false
        }
    }

    fun detached(candidate: ChatTaskService) {
        if (service !== candidate) return
        releasePromotion()
        service = null
        progress = null
        startedAtEpochMs = 0L
        val activeIds = (runningTasks.keys + listOfNotNull(executionId)).distinct()
        runningTasks.clear()
        executionId = null
        activeIds.forEach { (context as ThetaApplication).chat.stop(it, userAction = false) }
    }

    private fun stopService() {
        val current = service
        service = null
        current?.finish()
        releasePromotion()
    }

    private fun channels() {
        notifications.createNotificationChannel(TaskChannel.RUNNING.channel(context))
        notifications.createNotificationChannel(TaskChannel.ATTENTION.channel(context))
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(context, 83,
        floatingTaskIntent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        primaryDisplayOptions())

    private fun base(channel: String, text: String) = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_theta_waiting)
        .setColor(BRAND_COLOR)
        .setContentTitle(context.getString(R.string.app_name))
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setContentIntent(contentIntent())
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setOnlyAlertOnce(true)

    private fun showActive(service: ChatTaskService, token: String, progress: ChatTaskProgress) {
        if (!suppressLiveUpdate && fallbackToken != token && Build.VERSION.SDK_INT >= 36) {
            val allowed = runCatching {
                notifications.areNotificationsEnabled() && notifications.canPostPromotedNotifications()
            }.getOrDefault(false)
            if (allowed) {
                if (promotedToken != token) {
                    verification?.cancel()
                    verification = null
                    promotedToken = token
                    onLiveUpdate(token)
                }
                if (runCatching { service.show(notification(token, progress, promote = true)) }.isSuccess) {
                    verifyPromotion(service, token)
                    return
                }
            }
            fallbackToken = token
        }
        service.show(notification(token, progress, promote = false))
        releasePromotion()
    }

    // startForeground success only means admission. Check the OS flag after asynchronous posting.
    // Keep one check across fast tool changes and never demote a replacement run.
    private fun verifyPromotion(candidate: ChatTaskService, token: String) {
        if (verification?.isActive == true || Build.VERSION.SDK_INT < 36) return
        verification = scope.launch {
            repeat(2) {
                delay(750)
                if (service !== candidate || executionId != token || promotedToken != token || suppressLiveUpdate) return@launch
                val promoted = withContext(Dispatchers.IO) {
                    runCatching {
                        notifications.activeNotifications.any {
                            it.id == TASK_NOTIFICATION && it.tag == null &&
                                (it.notification.flags and Notification.FLAG_PROMOTED_ONGOING) != 0
                        }
                    }.getOrDefault(false)
                }
                if (promoted) return@launch
            }
            if (service !== candidate || executionId != token || promotedToken != token || suppressLiveUpdate) return@launch
            val current = progress ?: return@launch
            fallbackToken = token
            runCatching { candidate.show(notification(token, current, promote = false)) }
            releasePromotion()
        }
    }

    internal fun notification(
        token: String,
        progress: ChatTaskProgress,
        promote: Boolean,
        startedAtEpochMs: Long = this.startedAtEpochMs,
    ): Notification {
        val toolTitle = (progress as? ChatTaskProgress.Tool)?.let { localizedToolTitle(context, it.name, it.builtinToolKey) }.orEmpty()
        val isBgWait = progress is ChatTaskProgress.BackgroundWait
        val headline = when {
            progress is ChatTaskProgress.BackgroundWait -> context.getString(R.string.chat_task_waiting_background, progress.label)
            progress is ChatTaskProgress.Tool && toolTitle.isNotBlank() -> toolTitle
            progress is ChatTaskProgress.Tool -> context.getString(R.string.chat_capsule_tool)
            else -> context.getString(R.string.chat_task_title_model)
        }
        val body = when (progress) {
            is ChatTaskProgress.BackgroundWait -> headline
            is ChatTaskProgress.Tool -> context.getString(R.string.chat_task_tool, toolTitle.ifBlank { progress.name.take(80) })
            else -> context.getString(R.string.chat_task_model)
        }
        val open = contentIntent()
        // Let the mascot react to real phase changes without posting frames on a timer.
        val builder = Notification.Builder(context, TASK_CHANNEL)
            .setSmallIcon(when {
                isBgWait -> R.drawable.ic_chat_task
                progress is ChatTaskProgress.Tool -> R.drawable.ic_theta_working
                else -> R.drawable.ic_theta_thinking
            })
            .setColor(BRAND_COLOR)
            .setContentTitle(headline)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, context.getString(R.string.chat_task_action_open), open).build())
        if (!isBgWait) {
            builder.addAction(chatTaskSupplementAction(context, token))
                .addAction(chatTaskStopAction(context, token))
        }
        if (promote && !isBgWait && !suppressLiveUpdate && Build.VERSION.SDK_INT >= 36) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setStyle(Notification.BigTextStyle().bigText(""))
                .setShortCriticalText(context.getString(if (progress is ChatTaskProgress.Tool)
                    R.string.chat_capsule_tool else R.string.chat_capsule_model))
            if (startedAtEpochMs > 0L) {
                builder.setWhen(startedAtEpochMs)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
            }
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
            // Android 16 framework revisions differ on whether a promoted style needs colorization.
            val candidate = builder.build()
            if (candidate.hasPromotableCharacteristics()) return candidate
            builder.setColorized(true)
        } else {
            builder.setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
        }
        return builder.build()
    }

    override suspend fun result(sessionId: String, executionId: String, state: ChatState, notice: Int, attention: Boolean) {
        withContext(Dispatchers.Main.immediate) {
            runCatching { onResult(sessionId, executionId, state, notice, attention) }
                .onFailure { android.util.Log.w("ThetaChat", "Unable to present overlay result: ${it.javaClass.simpleName}") }
            runCatching { ChatResultNotifications.post(context, sessionId, executionId, state, notice, attention) }
                .onFailure { android.util.Log.w("ThetaChat", "Unable to post run result: ${it.javaClass.simpleName}") }
        }
    }

    private fun attention(progress: ChatTaskProgress) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val text = context.getString(if (progress == ChatTaskProgress.Approval)
            R.string.chat_task_approval else R.string.chat_task_recovery)
        notifications.notify(WAITING_NOTIFICATION, base(WAITING_CHANNEL, text).setAutoCancel(true).build())
    }
}

class ChatTaskService : Service() {
    private val presence get() = (application as ThetaApplication).chatTaskPresence
    private var latestStartId = 0
    private var wakeScope: CoroutineScope? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (!presence.attach(this, intent?.getStringExtra(EXECUTION_ID))) {
            try {
                show(Notification.Builder(this, TASK_CHANNEL).setSmallIcon(R.drawable.ic_chat_task)
                    .setContentTitle(getString(R.string.app_name)).build())
            } catch (error: Exception) {
                android.util.Log.e("ThetaChat", "Foreground admission failed: ${error.javaClass.simpleName}")
            } finally { finish() }
        }
        return START_NOT_STICKY
    }

    internal fun show(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) startForeground(TASK_NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(TASK_NOTIFICATION, notification)
        if (wakeScope == null) {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Theta:chat-task")
            lock.setReferenceCounted(false)
            wakeLock = lock
            wakeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope -> scope.launch {
                while (isActive) { lock.acquire(10 * 60_000L); delay(8 * 60_000L) }
            } }
        }
    }

    internal fun finish() {
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(latestStartId)
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        releaseWakeLock()
        presence.detached(this)
        super.onDestroy()
    }

    private fun releaseWakeLock() {
        wakeScope?.cancel()
        wakeScope = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }
}

class ChatTaskStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val token = intent.getStringExtra(EXECUTION_ID) ?: return
        (context.applicationContext as ThetaApplication).chat.stop(token)
    }
}
