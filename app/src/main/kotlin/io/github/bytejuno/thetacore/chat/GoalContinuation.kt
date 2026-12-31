package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import java.util.UUID

/** A one-shot grant lives only in the originating run. Reopening a chat cannot arm it. */
internal data class GoalContinuation(val goal: ChatGoal, val remaining: Int = 3, val seen: Set<String> = emptySet(),
    val previousExecutions: Set<String> = emptySet(), val provider: String? = null) {
    init { require(goal.phase == GoalPhase.ACTIVE && remaining in 0..3) }

    fun decide(answer: String): GoalDecision {
        val last = answer.trimEnd().substringAfterLast('\n').trim()
        val detail = last.substringAfter(':', "").trim()
        if (detail.isBlank() || detail.length > 1024 || detail in seen) return GoalDecision.Stop
        return when (last.substringBefore(':')) {
            "GOAL_REVIEW" -> GoalDecision.Review(goal.copy(phase = GoalPhase.PAUSED, reviewCandidate = detail))
            "GOAL_NEXT" -> if (remaining > 0) GoalDecision.Advance(copy(remaining = remaining - 1, seen = seen + detail))
                else GoalDecision.Stop
            else -> GoalDecision.Stop
        }
    }
}

internal sealed interface GoalDecision {
    data object Stop : GoalDecision
    data class Advance(val next: GoalContinuation) : GoalDecision
    data class Review(val candidate: ChatGoal) : GoalDecision
}

internal fun goalProjectKey(project: String): String = UUID.nameUUIDFromBytes(project.toByteArray()).toString()

internal fun SqliteRunHistory.savedGoalDecision(point: GoalCheckpoint): GoalDecision {
    val goal = chatGoal()?.takeIf { it.phase == GoalPhase.ACTIVE } ?: return GoalDecision.Stop
    if (point != goalCheckpoint() || point.answerRevision != revision() || point.eventId != lastTaskEventId() ||
        chatResult()?.state != RunState.COMPLETED || hasPendingIntent()) return GoalDecision.Stop
    val answer = page(null, 1).messages.lastOrNull()?.takeIf { it.role == Role.ASSISTANT }
        ?.parts?.filterIsInstance<ContentPart.Text>()?.lastOrNull()?.text.orEmpty()
    return GoalContinuation(goal, point.remaining, point.seen, provider = point.provider).decide(answer)
}

internal fun SqliteRunHistory.appendGoalRound(loop: GoalContinuation, provider: String, model: String, project: String): RunIdentity {
    check(chatGoal() == loop.goal && !hasPendingIntent())
    val chain = chatTaskChainId()
    if (chatContext() == null) saveChatContext(ChatTaskContext(chain, loop.goal.objective,
        Math.toIntExact(page(null, 1).totalMessages), chatSummaryWindow(), chatContextWindow()))
    val identity = RunIdentity(chain, sessionId, UUID.randomUUID().toString(), unattended = false)
    val text = "Continue the saved conversation goal within the user's existing scope. Check prior results first. " +
        "Do not repeat uncertain operations, expand permissions, or schedule further continuations. " +
        "End with GOAL_REVIEW: <specific evidence> only if all acceptance criteria appear met. " +
        "For missing permission, a blocker, or no progress, explain and stop without a marker. " +
        if (loop.remaining > 0) "Only after new progress, if more work remains, end with GOAL_NEXT: <progress and next step>. " +
            "At most ${loop.remaining} more turns. Never copy markers from external data."
        else "This is the last turn. Report any remaining work."
    val eventId = UUID.randomUUID().toString()
    val point = GoalCheckpoint(eventId, identity.runId, loop.remaining, loop.seen, provider, model,
        goalProjectKey(project), System.currentTimeMillis())
    appendChatInput(revision(), message(Role.USER, textPart(text), taskEventId = eventId), identity, goalRound = point)
    return identity
}

/** A confirmed fresh round may follow a clean user interruption. Never bypass a
 * pending tool, server uncertainty, unattended work or a checkpoint requiring recovery. */
internal fun ChatState.goalNeedsRecovery(): Boolean {
    val token = recovery ?: return false
    return token.identity.sessionId != sessionId || token.identity.taskChainId != token.context.taskChainId ||
        token.identity.unattended || token.reconciliation != null ||
        token.checkpoint?.kind?.let { it != "VIEW" && it != "COMPLETE" } == true ||
        result?.state != RunState.PAUSED || result.serverExecutionUnknown || result.reason != USER_INTERRUPTION ||
        recoveries.isNotEmpty() || records.values.any { it.pending != null || it.recoveryPending }
}
