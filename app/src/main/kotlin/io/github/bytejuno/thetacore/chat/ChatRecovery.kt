package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.run.*

internal enum class ChatRecoveryAction { RETRY, READMIT, SUMMARIZE, CONTINUE_SUMMARY, CONTINUE }

internal data class ChatRecoveryToken(
    val identity: RunIdentity,
    val revision: Long,
    val checkpoint: CheckpointInfo?,
    val reconciliation: RetryReconciliation?,
    val context: ChatTaskContext,
)

internal const val MAX_RECOVERY_WINDOW_TOKENS = 1_000_000L

internal fun isMemoryBudgetPause(checkpoint: CheckpointInfo?): Boolean =
    checkpoint?.kind == "PAUSED" &&
        checkpoint.pauseClass == "BUDGET" &&
        checkpoint.reason.startsWith("Request memory budget exceeded")

internal fun isMemoryBudgetReason(result: RunResult?): Boolean =
    result != null && result.state != RunState.COMPLETED &&
        result.reason.startsWith("Request memory budget exceeded")

internal fun isRecoveryWindowAtCeiling(state: ChatState): Boolean =
    needsBudgetReadmission(state.checkpoint) &&
        (state.contextWindowTokens ?: 0L) >= MAX_RECOVERY_WINDOW_TOKENS &&
        (state.summaryWindowTokens ?: 0L) >= MAX_RECOVERY_WINDOW_TOKENS

internal fun recoveryActions(state: ChatState): Set<ChatRecoveryAction> {
    val token = state.recovery ?: return emptySet()
    if (state.loading || state.active || state.pending || state.compacting || token.identity.unattended) return emptySet()
    if (token.identity.sessionId != state.sessionId || token.identity.taskChainId != token.context.taskChainId) return emptySet()
    if (token.reconciliation != null) return setOf(ChatRecoveryAction.RETRY)
    if (token.checkpoint?.canContinue == true) {
        if (state.checkpointSettingsChanged) return emptySet()
        val next = token.checkpoint.nextIdentity ?: return emptySet()
        return if (!next.unattended && next.sessionId == token.identity.sessionId && next.taskChainId == token.identity.taskChainId)
            setOf(ChatRecoveryAction.CONTINUE_SUMMARY) else emptySet()
    }
    if (needsBudgetReadmission(token.checkpoint)) {
        if (isMemoryBudgetPause(token.checkpoint) && isRecoveryWindowAtCeiling(state)) {
            return setOf(ChatRecoveryAction.CONTINUE)
        }
        val windows = setOf(ChatRecoveryAction.READMIT, ChatRecoveryAction.SUMMARIZE)
        return if (token.checkpoint?.manualViewId != null) windows + ChatRecoveryAction.CONTINUE else windows
    }
    return setOf(ChatRecoveryAction.CONTINUE, ChatRecoveryAction.SUMMARIZE)
}

internal fun validRecoveryWindow(
    action: ChatRecoveryAction,
    window: Long?,
    current: Long?,
    currentSummaryWindow: Long? = null,
    budgetPause: Boolean = false,
): Boolean {
    if (window == null || window !in 1024..MAX_RECOVERY_WINDOW_TOKENS) return false
    if (action == ChatRecoveryAction.READMIT && current != null && window <= current) return false
    if (budgetPause && action == ChatRecoveryAction.SUMMARIZE && current != null && currentSummaryWindow != null && window <= current) {
        return false
    }
    return true
}
