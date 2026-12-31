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
import android.net.Uri
import android.os.Build
import android.os.IBinder
import io.github.bytejuno.thetacore.overlay.ControlNotice
import io.github.bytejuno.thetacore.overlay.statusLabel
import io.github.bytejuno.thetacore.screen.virtualdisplay.ScreenPause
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
internal const val EXECUTION_ID = "execution_id"

internal class AndroidChatTaskPresence(
    private val context: Context,
    private val onLiveUpdate: (String?) -> Unit = {},
    private val onResult: (String, String, ChatState, Int, Boolean) -> Unit = { _, _, _, _, _ -> },
    private val output: (io.github.bytejuno.thetacore.sdk.TaskProgress?) -> Unit,
) : ChatTaskPresence {
    private data class RunningTask(
        val progress: ChatTaskProgress,
        val startedAtEpochMs: Long,
        val meta: ChatTaskRunMeta? = null,
    )
    private val gate = Mutex()
    private val runningTasks = linkedMapOf<String, RunningTask>()
    private data class WaitingTask(val id: String, val progress: ChatTaskProgress, val meta: ChatTaskRunMeta?)
    private val liveWaiting = linkedMapOf<String, WaitingTask>()
    private var finishedWaiting: WaitingTask? = null
    private var executionId: String? = null
    private var progress: ChatTaskProgress? = null
    private var activeMeta: ChatTaskRunMeta? = null
    private var startedAtEpochMs: Long = 0L
    private var suppressLiveUpdate: Boolean = false
    private var service: ChatTaskService? = null
    private var ready: CompletableDeferred<Unit>? = null
    private var lastNotificationSignature: String? = null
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

    private var control: ControlNotice? = null

    fun isWaitingForUser(token: String) = token in liveWaiting

    private fun canPromote(token: String, phase: ChatTaskProgress): Boolean =
        !suppressLiveUpdate && phase != ChatTaskProgress.Approval && phase != ChatTaskProgress.Recovery &&
            control?.takeIf { it.executionId == token }?.overlayOwned != true

    /** Main-thread callback. A real screen route takes precedence over unrelated model updates. */
    fun setScreenControl(notice: ControlNotice?) {
        if (control == notice) return
        control = notice
        fallbackToken = null
        val current = service ?: return
        val token = notice?.executionId?.takeIf { it in runningTasks } ?: executionId ?: return
        val task = runningTasks[token] ?: return
        selectTask(token, task)
        runCatching { showActive(current, token, task.progress) }.onFailure { releasePromotion() }
    }

    /** ColorOS can report PROMOTED_ONGOING while hiding the foreground app's capsule. */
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

    override suspend fun update(executionId: String, progress: ChatTaskProgress) = update(executionId, progress, null)

    override suspend fun update(executionId: String, progress: ChatTaskProgress, meta: ChatTaskRunMeta?) = withContext(Dispatchers.Main.immediate) { gate.withLock {
        val isWaiting = progress == ChatTaskProgress.Approval || progress == ChatTaskProgress.Recovery
        if (isWaiting) {
            val previous = runningTasks.remove(executionId)
            val waiting = WaitingTask(executionId, progress, meta ?: previous?.meta ?: liveWaiting[executionId]?.meta)
            if (previous == null && liveWaiting[executionId] == waiting) return@withLock
            liveWaiting[executionId] = waiting
        } else {
            val clearFinished = progress !is ChatTaskProgress.BackgroundWait && finishedWaiting != null
            val previousWaiting = liveWaiting.remove(executionId)
            val hadWaiting = previousWaiting != null || clearFinished
            if (clearFinished) finishedWaiting = null
            val existing = runningTasks[executionId]
            val mergedMeta = meta ?: existing?.meta ?: previousWaiting?.meta
            if (!hadWaiting && existing?.progress == progress && existing.meta == mergedMeta && service != null) {
                return@withLock
            }
            runningTasks[executionId] = RunningTask(progress, existing?.startedAtEpochMs ?: System.currentTimeMillis(), mergedMeta)
        }
        try {
            channels()
            reconcilePresence(preferredExecutionId = executionId.takeUnless { isWaiting })
        } catch (error: Exception) {
            if (!isWaiting) runningTasks.remove(executionId)
            recoverPresentation()
            if (error is CancellationException) throw error
            throw ChatTaskPresenceException(error)
        }
    } }

    override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) = withContext(Dispatchers.Main.immediate) { gate.withLock {
        val running = runningTasks.remove(executionId)
        val pending = liveWaiting.remove(executionId)
        val finished = finishedWaiting?.takeIf { it.id == executionId }
        if (waiting != null) finishedWaiting = WaitingTask(executionId, waiting, running?.meta ?: pending?.meta ?: finished?.meta)
        else if (finished != null) finishedWaiting = null
        else if (running == null && pending == null && this@AndroidChatTaskPresence.executionId != executionId) return@withLock
        runCatching { channels(); reconcilePresence(preferredExecutionId = null) }
            .onFailure { recoverPresentation() }
    } }

    private fun waitingTask() = liveWaiting.values.lastOrNull() ?: finishedWaiting

    private suspend fun reconcilePresence(preferredExecutionId: String?) {
        val waitingEntry = waitingTask()
        if (waitingEntry != null) attention(waitingEntry)
        else notifications.cancel(WAITING_NOTIFICATION)

        // A monitor keeps the slot alive after execution, never steals it from a real run.
        val activeId = selectPresenceId(runningTasks, control?.executionId, preferredExecutionId, executionId) {
            it.progress is ChatTaskProgress.BackgroundWait
        }

        if (activeId == null) {
            clearActive()
            output(waitingEntry?.let { it.progress.outputTask(it.id) })
            return
        }
        val activeTask = runningTasks.getValue(activeId)
        selectTask(activeId, activeTask)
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

    // Restore only the presentation of an existing owner; never admit or restart a run here.
    private fun recoverPresentation() {
        val id = selectPresenceId(runningTasks, control?.executionId, null, executionId) {
            it.progress is ChatTaskProgress.BackgroundWait
        }
        if (id == null) {
            clearActive()
            runCatching { output(waitingTask()?.let { it.progress.outputTask(it.id) }) }
            return
        }
        val task = runningTasks.getValue(id)
        selectTask(id, task)
        lastNotificationSignature = null
        service?.let { runCatching { showActive(it, id, task.progress) }.onFailure { releasePromotion() } }
        runCatching { output(task.progress.outputTask(id)) }
    }

    private fun clearActive() {
        executionId = null
        progress = null
        activeMeta = null
        lastNotificationSignature = null
        fallbackToken = null
        startedAtEpochMs = 0L
        ready?.cancel()
        ready = null
        stopService()
    }

    private fun selectTask(activeId: String, activeTask: RunningTask) {
        val switched = this.executionId != activeId
        this.executionId = activeId
        this.progress = activeTask.progress
        this.activeMeta = activeTask.meta
        this.startedAtEpochMs = activeTask.startedAtEpochMs
        if (switched) {
            fallbackToken = null
            lastNotificationSignature = null
        }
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
        activeMeta = null
        lastNotificationSignature = null
        startedAtEpochMs = 0L
        val activeIds = runningTasks.filterValues { it.progress !is ChatTaskProgress.BackgroundWait }.keys.toList()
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

    private fun contentIntent(sessionId: String? = null): PendingIntent {
        // Extras are not part of PendingIntent identity; even distinct sessions can share a hash.
        val intent = floatingTaskIntent(context, sessionId)
        if (!sessionId.isNullOrBlank()) intent.data = Uri.fromParts("theta-chat-task", sessionId, null)
        return PendingIntent.getActivity(
            context,
            83,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            primaryDisplayOptions(),
        )
    }

    private fun base(channel: String, text: String, sessionId: String?) = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_theta_waiting)
        .setColor(io.github.bytejuno.thetacore.overlay.resolveOverlayThemePalette(context).primary)
        .setContentTitle(context.getString(R.string.app_name))
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setContentIntent(contentIntent(sessionId))
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setOnlyAlertOnce(true)

    private fun showActive(service: ChatTaskService, token: String, progress: ChatTaskProgress) {
        // A paused screen task can stay visible indefinitely. Only active work needs the CPU.
        val paused = control?.takeIf { it.pause == ScreenPause.PAUSED }?.executionId
        service.keepAwake = runningTasks.any { (id, task) ->
            id != paused && (task.progress as? ChatTaskProgress.BackgroundWait)?.alarmOnly != true
        }
        if (!service.keepAwake) service.releaseWakeLock()
        val promote = canPromote(token, progress) && fallbackToken != token && Build.VERSION.SDK_INT >= 36
        val notice = control?.takeIf { it.executionId == token }
        val signature = "${token}|${promote}|${runningTasks.size}|${activeMeta?.sessionId}|${activeMeta?.title}|${progress}|$notice|${service.keepAwake}"
        if (signature == lastNotificationSignature && (promotedToken == token) == promote) return
        if (promote) {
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
                    lastNotificationSignature = signature
                    verifyPromotion(service, token)
                    return
                }
            }
            fallbackToken = token
        }
        val fallbackSig = "${token}|false|${runningTasks.size}|${activeMeta?.sessionId}|${activeMeta?.title}|${progress}|$notice|${service.keepAwake}"
        service.show(notification(token, progress, promote = false))
        lastNotificationSignature = fallbackSig
        releasePromotion()
    }

    // startForeground success only means admission. Check the OS flag after asynchronous posting.
    // Keep one check across fast tool changes and never demote a replacement run.
    private fun verifyPromotion(candidate: ChatTaskService, token: String) {
        if (verification?.isActive == true || Build.VERSION.SDK_INT < 36) return
        fun stillEligible() = service === candidate && executionId == token && promotedToken == token &&
            progress?.let { canPromote(token, it) } == true
        verification = scope.launch {
            repeat(2) {
                delay(750)
                if (!stillEligible()) return@launch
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
            if (!stillEligible()) return@launch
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
        meta: ChatTaskRunMeta? = this.activeMeta,
        runningCount: Int = this.runningTasks.size.coerceAtLeast(1),
    ): Notification {
        val notice = control?.takeIf { it.executionId == token }
        val target = notice?.target
        val toolTitle = (progress as? ChatTaskProgress.Tool)?.let { localizedToolTitle(context, it.name, it.builtinToolKey) }.orEmpty()
        val isBgWait = progress is ChatTaskProgress.BackgroundWait
        val delegation = isBgWait && isDelegationPresence(token)
        val headline = when {
            target != null -> context.getString(target.statusLabel(notice.pause))
            delegation -> context.getString(R.string.chat_background_delegation)
            isBgWait -> context.getString(R.string.chat_wakeup_codex_watching)
            progress is ChatTaskProgress.Tool && toolTitle.isNotBlank() -> toolTitle
            progress is ChatTaskProgress.Tool -> context.getString(R.string.chat_capsule_tool)
            else -> context.getString(R.string.chat_task_title_model)
        }
        val body = if (notice?.pause != null) context.getString(R.string.main_screen_pause_notice) else when (progress) {
            is ChatTaskProgress.BackgroundWait -> if (promote || delegation) headline else
                context.getString(R.string.chat_task_waiting_background, progress.label)
            is ChatTaskProgress.Tool -> context.getString(R.string.chat_task_tool, toolTitle.ifBlank { progress.name.take(80) })
            else -> context.getString(R.string.chat_task_model)
        }
        val open = contentIntent(meta?.sessionId)
        val isPromoted = promote && canPromote(token, progress) && Build.VERSION.SDK_INT >= 36
        val promotedTitle = when {
            target != null -> headline
            runningCount > 1 -> context.getString(R.string.chat_live_update_running_count, runningCount)
            !meta?.title.isNullOrBlank() -> meta!!.title!!
            else -> headline
        }
        val brandColor = io.github.bytejuno.thetacore.overlay.resolveOverlayThemePalette(context).primary
        val phaseIcon = when {
            notice?.pause != null -> R.drawable.ic_floating_pause
            isBgWait -> R.drawable.ic_chat_task
            target != null || progress is ChatTaskProgress.Tool -> R.drawable.ic_theta_working
            else -> R.drawable.ic_theta_thinking
        }
        // Let the mascot react to real phase changes without posting frames on a timer.
        val builder = Notification.Builder(context, TASK_CHANNEL)
            .setSmallIcon(phaseIcon)
            .setColor(brandColor)
            .setContentTitle(if (isPromoted) promotedTitle else headline)
            .setContentText(body)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (isPromoted) {
            val publicNotification = Notification.Builder(context, TASK_CHANNEL)
                .setSmallIcon(phaseIcon)
                .setColor(brandColor)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(if (isBgWait) headline else context.getString(R.string.chat_task_title_model))
                .build()
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setShowWhen(false)
                .setShortCriticalText(context.getString(when (notice?.pause) {
                    ScreenPause.PAUSED -> R.string.main_screen_paused_short
                    ScreenPause.PAUSING -> R.string.main_screen_pausing
                    null -> target?.shortLabel ?: when {
                        delegation -> R.string.chat_capsule_delegation
                        isBgWait -> R.string.chat_capsule_monitor
                        progress is ChatTaskProgress.Tool -> R.string.chat_capsule_tool
                        else -> R.string.chat_capsule_model
                    }
                }))
                .setPublicVersion(publicNotification)
            // Call the official API 36+ setter when available at runtime; keep the extra for Robolectric SDK 36 stubs.
            runCatching {
                builder.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                    .invoke(builder, true)
            }
            builder.extras.putBoolean("android.requestPromotedOngoing", true)
            // Android 16 framework revisions differ on whether a promoted style needs colorization.
            // brandColor is already set above, so colorized fallback renders cleanly.
            val candidate = builder.build()
            if (candidate.hasPromotableCharacteristics()) return candidate
            builder.setColorized(true)
        } else {
            builder.setStyle(Notification.BigTextStyle().bigText(body))
                .addAction(Notification.Action.Builder(null, context.getString(R.string.chat_task_action_open), open).build())
            if (!isBgWait) {
                builder.addAction(chatTaskSupplementAction(context, token))
                    .addAction(chatTaskStopAction(context, token))
            }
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

    private fun attention(task: WaitingTask) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val text = context.getString(if (task.progress == ChatTaskProgress.Approval)
            R.string.chat_task_approval else R.string.chat_task_recovery)
        notifications.notify(WAITING_NOTIFICATION, base(WAITING_CHANNEL, text, task.meta?.sessionId).setAutoCancel(true).build())
    }
}

class ChatTaskService : Service() {
    internal var keepAwake = true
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
        if (keepAwake && wakeScope == null) {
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

    internal fun releaseWakeLock() {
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
