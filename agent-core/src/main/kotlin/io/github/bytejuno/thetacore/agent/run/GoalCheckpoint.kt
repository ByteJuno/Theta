package io.github.bytejuno.thetacore.agent.run

import kotlinx.serialization.Serializable

/** Progress only. Neither this record nor an assistant response grants permission to run. */
@Serializable
data class GoalCheckpoint(
    val eventId: String,
    val runId: String,
    val remaining: Int,
    val seen: Set<String>,
    val provider: String,
    val model: String,
    val projectKey: String,
    val startedAt: Long,
    val answerRevision: Long? = null,
) {
    init {
        require(eventId.isNotBlank() && runId.isNotBlank() && remaining in 0..3)
        require(seen.size == 3 - remaining && seen.all { it.isNotBlank() && it.length <= 1024 })
        require(answerRevision == null || answerRevision > 0)
    }
    val round: Int get() = 4 - remaining
}
