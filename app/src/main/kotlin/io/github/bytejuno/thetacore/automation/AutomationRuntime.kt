package io.github.bytejuno.thetacore.automation

import android.content.Context
import androidx.work.*
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.memory.MemoryPrompt
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.provider.ProviderSettingsException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

internal class WorkTaskScheduler(private val context: Context) : TaskScheduler {
    private val work by lazy { WorkManager.getInstance(context) }
    override suspend fun enqueue(task: ScheduledTask, token: String, at: Long, trial: Boolean) = withContext(Dispatchers.IO) {
        val request = OneTimeWorkRequestBuilder<AutomationWorker>()
            .setInputData(workDataOf("id" to task.id, "revision" to task.revision, "token" to token, "trial" to trial))
            .setInitialDelay((at - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .addTag("automation:${task.id}").build()
        // Per-occurrence identity avoids replacing/cancelling a currently running predecessor.
        work.enqueueUniqueWork("automation:${task.id}:$token", ExistingWorkPolicy.KEEP, request).result.get()
        if (!trial && task.schedule.exactWakeup && at > System.currentTimeMillis()) {
            TaskAlarm.schedule(context, task.id, token, at)
        }
        Unit
    }
    override suspend fun enqueueEvent(task: ScheduledTask, token: String, eventContext: String) = withContext(Dispatchers.IO) {
        val request = OneTimeWorkRequestBuilder<AutomationWorker>()
            .setInputData(workDataOf("id" to task.id, "revision" to task.revision, "token" to token,
                "event" to true, "eventContext" to eventContext))
            .addTag("automation:${task.id}").build()
        work.enqueueUniqueWork("automation:${task.id}:$token", ExistingWorkPolicy.KEEP, request).result.get()
        Unit
    }
    override suspend fun expedite(task: ScheduledTask, token: String) = withContext(Dispatchers.IO) {
        // Do not replace an already running worker. Both deliveries must acquire the same durable claim.
        val request = OneTimeWorkRequestBuilder<AutomationWorker>()
            .setInputData(workDataOf("id" to task.id, "revision" to task.revision, "token" to token, "alarm" to true))
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag("automation:${task.id}").build()
        work.enqueueUniqueWork("automation-wake:${task.id}:$token", ExistingWorkPolicy.KEEP, request).result.get()
        Unit
    }
    override suspend fun cancelTrial(id: String, token: String) = withContext(Dispatchers.IO) {
        work.cancelUniqueWork("automation:$id:$token").result.get()
        Unit
    }
    override suspend fun cancel(id: String) = withContext(Dispatchers.IO) {
        TaskAlarm.cancel(context, id)
        work.cancelAllWorkByTag("automation:$id").result.get(); Unit
    }
}

internal class AutomationRuntime(val host: ThetaApplication) {
    val tasks = ScheduledTasks(ScheduledTaskStore(host.noBackupFilesDir), WorkTaskScheduler(host))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val eventMonitor = EventTriggerMonitor(host, tasks, scope)
    fun onSharedContent(sourcePackage: String, mimeType: String, title: String, text: String) {
        eventMonitor.onSharedContent(sourcePackage, mimeType, title, text)
    }
    fun install() { scope.launch {
        try {
            tasks.initialize()
            eventMonitor.start()
        }
        catch (_: Exception) { android.util.Log.e("ThetaAutomation", "Scheduled task recovery failed") }
    } }
    suspend fun run(task: ScheduledTask, token: String, presence: ChatTaskPresence,
        eventContext: String? = null, onCancelledOutcome: (ScheduledOutcome) -> Unit): ScheduledOutcome {
        return runOutsideSafeMode(::blocked, { host.plugins.restore() }) {
            val selected = try { host.providerSettings.snapshotForScheduledRun(task.modelChoice) }
            catch (e: ProviderSettingsException) {
                if (e.failure != ProviderSettingsException.Failure.NOT_CONFIGURED) throw e
                return@runOutsideSafeMode ScheduledOutcome(ScheduledStatus.NO_MODEL)
            }
            val snapshot = selected.snapshot
            val requested = TaskRunModel(selected.providerName, snapshot.settings.model, snapshot.settings.parameters.reasoningLevel)
            val data = host.plugins.activePromptData()
            val persona = task.personaId?.let { id -> requireNotNull(data.personas.singleOrNull { it.id == id }) }
            val store = requireNotNull(host.hostTools().sessionStore)
            val memory = if (task.toolScope.includeMemory)
                MemoryPrompt.section(store.memories.promptEntries()) else ""
            val boundGroup = task.groupId?.let { gid -> store.sessionMetadata.listGroups().firstOrNull { it.id == gid } }
            val scheduledTools = task.runTools(token)
            val prompts = ChatPromptSnapshot(data, persona, memorySection = task.notebook.appendTo(memory, scheduledTools))
            val effectivePrompt = combineEventPrompt(eventContext, task.prompt)
            host.chat.scheduledRuns.run(effectivePrompt, ScheduledChatContext(snapshot, prompts, presence,
                scheduledTools = scheduledTools, onCancelledOutcome = onCancelledOutcome, toolScope = task.toolScope,
                archive = io.github.bytejuno.thetacore.agent.ledger.TaskArchiveKey(task.id, task.name,
                    requireNotNull(task.lastAt), task.channel, boundGroup?.id),
                reuseSession = task.reuseSession,
                reuseSessionId = task.persistentSessionId.takeIf { task.reuseSession },
                projectGroup = boundGroup),
                admitted = { !blocked() && tasks.admitted(task.id, task.revision, token) },
                bound = { tasks.bound(task.id, token, it, requested) })
        }
    }
    private fun blocked() = host.crashRecovery.policy.let { it.skipCode || it.skipData }
}

/** Both the cold policy and the latched restore policy must permit background execution. */
internal suspend fun runOutsideSafeMode(blocked: () -> Boolean, restore: suspend () -> Unit,
    execute: suspend () -> ScheduledOutcome): ScheduledOutcome {
    if (blocked()) return ScheduledOutcome(ScheduledStatus.SAFE_MODE)
    restore()
    if (blocked()) return ScheduledOutcome(ScheduledStatus.SAFE_MODE)
    return execute()
}

class AutomationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val host = applicationContext as ThetaApplication
        val runtime = host.automation
        val id = inputData.getString("id") ?: return@withContext Result.failure()
        val revision = inputData.getString("revision") ?: return@withContext Result.failure()
        val token = inputData.getString("token") ?: return@withContext Result.failure()
        runtime.tasks.initialize()
        var outcome = ScheduledOutcome(ScheduledStatus.INTERRUPTED)
        var accepted: TaskClaim.Accepted? = null
        val isEvent = inputData.getBoolean("event", false)
        val eventContext = inputData.getString("eventContext")
        try {
            val task = when (val claim = runtime.tasks.claim(id, revision, token,
                inputData.getBoolean("trial", false), inputData.getBoolean("alarm", false), event = isEvent)) {
                is TaskClaim.Accepted -> { accepted = claim; claim.task }
                TaskClaim.Retry -> return@withContext Result.retry()
                TaskClaim.Ignored -> return@withContext Result.success()
            }
            val presence = object : ChatTaskPresence {
                override suspend fun update(executionId: String, progress: ChatTaskProgress) {
                    setForeground(automationForeground(host, task, executionId))
                }
                override suspend fun finish(executionId: String, waiting: ChatTaskProgress?) = Unit
            }
            outcome = runtime.run(task, token, presence, eventContext = eventContext) { final ->
                // Preserve a completed result that won the race with cancellation. Only a confirmed,
                // tool-free local interruption can be labelled as a clean manual stop.
                outcome = if (final.status == ScheduledStatus.COMPLETE || final.status == ScheduledStatus.STOPPED) final else
                    ScheduledOutcome(ScheduledStatus.INTERRUPTED, cleanInterruption = final.cleanInterruption)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: ScheduledSessionBusyException) { outcome = ScheduledOutcome(ScheduledStatus.BUSY) }
        catch (_: Exception) { outcome = ScheduledOutcome(ScheduledStatus.FAILED) }
        finally { withContext(NonCancellable) {
            // A duplicate delivery which failed admission must never finish the live occurrence.
            accepted?.let { claim ->
                runtime.tasks.finish(id, token, outcome)?.let { result ->
                    val report = outcome.report?.takeIf { result.status == ScheduledStatus.COMPLETE &&
                        TASK_REPORT_KEY in claim.task.runTools(token) }
                    val trial = inputData.getBoolean("trial", false)
                    val discarded = result.sessionId?.let { sid ->
                        if (result.shouldDiscardUnchangedArchive(claim.previous, report, trial)) {
                            runCatching { host.chat.discardArchivedSession(sid) }.getOrDefault(false).also { removed ->
                                if (removed) runCatching { runtime.tasks.clearDiscardedRunSession(result.id, sid) }
                            }
                        } else false
                    } == true
                    if (!discarded && !result.reuseSession && result.retentionLimit > 0) {
                        runCatching { host.chat.pruneTaskArchive(result.id, result.retentionLimit) }
                    }
                    if (result.delivery.shouldNotify(claim.previous, result, report)) {
                        val notified = if (discarded) result.copy(sessionId = null) else result
                        notifyAutomation(host, if (report == null) notified else notified.copy(summary = report.summary))
                    }
                }
            }
        } }
        Result.success()
    }
}
