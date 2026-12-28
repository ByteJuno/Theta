package io.github.bytejuno.thetacore.chat

import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.ChatGoal
import io.github.bytejuno.thetacore.agent.run.GoalItem
import io.github.bytejuno.thetacore.agent.run.GoalPhase
import io.github.bytejuno.thetacore.agent.run.GoalPlan
import io.github.bytejuno.thetacore.chat.markdown.MarkdownBlock
import io.github.bytejuno.thetacore.chat.markdown.MarkdownDocument
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.uiStrings

private val invisibleControls = Regex("[\\p{Cc}\u061c\u200b\u200e\u200f\u2028-\u202e\u2066-\u2069\ufeff]")

/** Only explicit, two-level checklists. Never interpret model checkmarks as verified work.
 * Reject rather than truncate, reparent, or silently drop part of a task. */
internal fun replyChecklist(documents: Map<Int, MarkdownDocument>, existing: List<GoalItem>): List<GoalItem>? {
    val lines = mutableListOf<String>()
    fun visit(entry: MarkdownBlock.ListEntry, depth: Int): Boolean {
        if (entry.checked != null) {
            if (depth > 1 || existing.size + lines.size >= GoalPlan.MAX_ITEMS) return false
            val paragraph = entry.blocks.firstOrNull() as? MarkdownBlock.Paragraph ?: return false
            val title = paragraph.runs.joinToString("") { it.text }.trim()
            if (title.isBlank() || title.length > 120 || invisibleControls.containsMatchIn(title)) return false
            lines += (if (depth == 1) "  [ ] " else "[ ] ") + title
        }
        for ((index, block) in entry.blocks.withIndex()) {
            if (block is MarkdownBlock.ListEntry) {
                if ((entry.checked == null) != (block.checked == null)) return false
                if (!visit(block, depth + 1)) return false
            } else if (index != 0 && entry.checked != null) return false
        }
        return true
    }
    for (doc in documents.toSortedMap().values) {
        if (doc.plainFallback) return null
        for (block in doc.blocks) if (block is MarkdownBlock.ListEntry && !visit(block, 0)) return null
    }
    if (lines.isEmpty()) return null
    val additions = GoalPlan.parse(lines.joinToString("\n")) ?: return null
    val roots = existing.filterNot { it.child }.mapTo(mutableSetOf()) { it.title }
    if (additions.any { !it.child && !roots.add(it.title) }) return null
    return existing + additions
}

internal fun ChatState.canImportChecklist(): Boolean = sessionId != null && !active && !loading && !compacting &&
    !showingOlder && !interruptedTurn && interruptedGoal == null && goalRound == null && recovery == null && archivedTask == null &&
    character == null && queued == null && followUps.isEmpty() && pendingWakeups.isEmpty() &&
    toolInputs.isEmpty() && recoveries.isEmpty() && (chatGoal == null || chatGoal.phase == GoalPhase.ACTIVE)

@Composable
internal fun ReplyChecklist(state: ChatState, documents: Map<Int, MarkdownDocument>, save: (ChatGoal?) -> Unit) {
    if (!state.canImportChecklist()) return
    val goal = state.chatGoal
    val plan = remember(documents, goal) { replyChecklist(documents, goal?.plan.orEmpty()) } ?: return
    var open by remember(state.sessionId, goal, plan) { mutableStateOf(false) }
    val added = plan.size - goal?.plan.orEmpty().size
    ThetaFilterChip(false, { open = true }, uiStrings().get(R.string.reply_task_import, added))
    if (open) GoalSheet(state, save, runGoal = null, stop = {}, importedPlan = plan) { open = false }
}
