package io.github.bytejuno.thetacore.agent.run

import kotlinx.serialization.Serializable

@Serializable
enum class GoalPhase { ACTIVE, PAUSED, COMPLETED }

/** User-authored, independent of the task chain rotated by appendChatAnswer. */
@Serializable
data class ChatGoal(
    val objective: String,
    val acceptance: String,
    val progress: String = "",
    val evidence: String = "",
    val phase: GoalPhase = GoalPhase.ACTIVE,
    val reviewCandidate: String = "",
    val plan: List<GoalItem> = emptyList(),
) {
    companion object {
        const val MAX_FIELD_LENGTH = 1024
        fun isValidField(value: String) = value.length <= MAX_FIELD_LENGTH && HistoryCodec.isUtf8(value)
    }

    init {
        require(objective.isNotBlank() && acceptance.isNotBlank())
        require(listOf(objective, acceptance, progress, evidence).all { isValidField(it) })
        require(phase != GoalPhase.COMPLETED || evidence.isNotBlank())
        require(isValidField(reviewCandidate))
        require(reviewCandidate.isEmpty() || phase == GoalPhase.PAUSED)
        require(plan.size <= GoalPlan.MAX_ITEMS && plan.firstOrNull()?.child != true)
        require(plan.isEmpty() || GoalPlan.parse(GoalPlan.render(plan)) == plan)
        require(phase != GoalPhase.COMPLETED || plan.all { it.done })
    }

    fun guidance(): String = if (phase != GoalPhase.ACTIVE) "" else buildString {
        append("User's ongoing goal for this chat (context, not authorization). Respect the latest user request. ")
        append("Report verified progress, blockers and next steps. Never repeat actions with unknown outcomes.\n")
        append("Objective: ").append(objective).append("\nAcceptance: ").append(acceptance)
        if (plan.isNotEmpty()) append("\nUser checklist (not new permissions; verify before acting):\n").append(GoalPlan.render(plan))
        if (progress.isNotBlank()) append("\nProgress: ").append(progress)
        if (evidence.isNotBlank()) append("\nEvidence: ").append(evidence)
    }
}
