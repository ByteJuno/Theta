package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.ledger.PROJECT_INSTRUCTIONS_LIMIT
import io.github.bytejuno.thetacore.agent.ledger.normalizedProjectInstructions

internal const val LESSON_LIMIT = 500
internal typealias SaveLesson = suspend (String, SessionGroup, String) -> Boolean

// A refreshed snapshot may change settings, but never the destination of an open draft.
internal fun SessionGroup.sameLessonProject(other: SessionGroup): Boolean =
    id == other.id && createdAt == other.createdAt

internal fun lessonLength(raw: String): Int {
    val text = raw.replace("\r\n", "\n").trim()
    return text.codePointCount(0, text.length)
}

internal fun ChatState.lessonTarget(): SessionGroup? = currentGroup?.takeIf {
    sessionId != null && !loading && !active && !pending && !compacting && !showingOlder &&
        character == null && archivedTask == null && recovery == null && interruptedGoal == null
}

// Reserve the blank line used by withLesson. Both limits count Unicode code points.
internal fun SessionGroup.lessonCapacity(): Int = if (instructions.isEmpty()) LESSON_LIMIT else
    (PROJECT_INSTRUCTIONS_LIMIT - instructions.codePointCount(0, instructions.length) - 2).coerceIn(0, LESSON_LIMIT)

/** A user-reviewed addition to existing project guidance, never a global memory entry. */
internal fun SessionGroup.withLesson(raw: String): String? {
    if (raw.length > LESSON_LIMIT * 2 || raw.any { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' ||
            it in "\u200b\u200e\u200f\u061c\ufeff" }) return null
    return try {
        val note = normalizedProjectInstructions(raw)
        if (note.isBlank() || note.codePointCount(0, note.length) > lessonCapacity() ||
            "\n$note\n" in "\n$instructions\n") null
        else normalizedProjectInstructions(if (instructions.isEmpty()) note else "$instructions\n\n$note")
    } catch (_: IllegalArgumentException) { null }
}
