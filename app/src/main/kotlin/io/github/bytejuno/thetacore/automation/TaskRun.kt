package io.github.bytejuno.thetacore.automation

/** Result metadata only. No occurrence token or worker input is retained in the timeline. */
internal const val TASK_RUN_LIMIT = 50
internal data class TaskRun(
    val startedAt: Long,
    val finishedAt: Long?,
    val trial: Boolean?,
    val status: ScheduledStatus,
    val sessionId: String?,
    val modelId: String?,
    val zone: String?,
    val preview: String,
    val report: TaskReport? = null,
) {
    init {
        require(status != ScheduledStatus.READY && status != ScheduledStatus.RUNNING)
        require(finishedAt == null || finishedAt >= startedAt)
        require(sessionId == null || sessionId.length <= 512)
        require(modelId == null || modelId.length <= 256)
        require(preview.length <= 180)
        require(report == null || (trial == false && status == ScheduledStatus.COMPLETE &&
            report.summary.isNotBlank() && report.summary.length <= 300))
        if (zone != null) java.time.ZoneId.of(zone)
    }
}

private fun ScheduledTask.snapshotRun(finishedAt: Long?, legacy: Boolean = false): TaskRun? {
    val start = lastAt ?: return null
    if (status == ScheduledStatus.RUNNING || status == ScheduledStatus.READY) return null
    val text = summary.trim().take(180).dropLastWhile { it.isHighSurrogate() }
    return TaskRun(start, finishedAt?.takeIf { it >= start }, lastToken?.startsWith("trial-"), status,
        sessionId?.takeIf { it.length <= 512 }, model.modelId.takeUnless { legacy },
        schedule.zone.takeUnless { legacy }, text)
}

/** Version 1 books know the last result but may have changed model or zone since it ran. */
internal fun ScheduledTask.completedRuns(): List<TaskRun> = runs.ifEmpty {
    listOfNotNull(snapshotRun(null, legacy = true))
}

internal fun ScheduledTask.recordResult(finishedAt: Long?, report: TaskReport? = null): ScheduledTask {
    val result = snapshotRun(finishedAt) ?: return this
    return copy(runs = listOf(result.copy(report = report)) + runs.take(TASK_RUN_LIMIT - 1))
}
