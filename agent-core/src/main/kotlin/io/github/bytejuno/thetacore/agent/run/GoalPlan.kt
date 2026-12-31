package io.github.bytejuno.thetacore.agent.run

import kotlinx.serialization.Serializable

/** A user-maintained checklist, not a tool authorization or model supplied proof. */
@Serializable
data class GoalItem(val title: String, val child: Boolean = false, val done: Boolean = false) {
    init {
        require(title.isNotBlank() && title.length <= 120 && title.none { it.isISOControl() } && HistoryCodec.isUtf8(title))
    }
}

object GoalPlan {
    const val MAX_ITEMS = 24
    const val MAX_TEXT_LENGTH = 3400

    fun parse(text: String): List<GoalItem>? {
        if (text.length > MAX_TEXT_LENGTH) return null
        val items = mutableListOf<GoalItem>()
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            val child = line.first().isWhitespace()
            if ((items.isEmpty() && child) || items.size >= MAX_ITEMS) return null
            val body = line.trim()
            val checked = body.startsWith("[x] ", ignoreCase = true)
            val title = if (checked || body.startsWith("[ ] ")) body.drop(4).trim() else body
            if (title.isBlank() || title.length > 120 || title.any { it.isISOControl() } || !HistoryCodec.isUtf8(title)) return null
            items += GoalItem(title, child, checked)
        }
        return items.mapIndexed { i, item ->
            if (!item.child && items.getOrNull(i + 1)?.child == true) {
                item.copy(done = items.drop(i + 1).takeWhile { it.child }.all { it.done })
            } else item
        }
    }

    fun render(items: List<GoalItem>): String = items.joinToString("\n") {
        (if (it.child) "  " else "") + (if (it.done) "[x] " else "[ ] ") + it.title
    }

    fun leaves(items: List<GoalItem>) = items.filterIndexed { i, item -> item.child || items.getOrNull(i + 1)?.child != true }

    fun toggle(items: List<GoalItem>, index: Int): List<GoalItem> {
        val selected = items[index]
        val end = if (selected.child) index + 1 else index + 1 + items.drop(index + 1).takeWhile { it.child }.size
        val updated = items.mapIndexed { i, item -> if (i in index until end) item.copy(done = !selected.done) else item }
        return requireNotNull(parse(render(updated)))
    }
}
