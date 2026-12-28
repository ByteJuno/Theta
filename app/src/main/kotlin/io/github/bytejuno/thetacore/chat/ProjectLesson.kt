package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.SessionGroup
import io.github.bytejuno.thetacore.agent.ledger.normalizedProjectInstructions

internal const val LESSON_LIMIT = 500
internal typealias SaveLesson = suspend (String, SessionGroup, String) -> Boolean

internal fun ChatState.lessonTarget(): SessionGroup? = currentGroup?.takeIf {
    sessionId != null && !loading && !active && !pending && !compacting && !showingOlder &&
        character == null && archivedTask == null && recovery == null && interruptedGoal == null
}

/** A user-reviewed addition to existing project guidance, never a global memory entry. */
internal fun SessionGroup.withLesson(raw: String): String? {
    if (raw.length > LESSON_LIMIT * 2 || raw.any { it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' ||
            it in "\u200b\u200e\u200f\u061c\ufeff" }) return null
    return try {
        val note = normalizedProjectInstructions(raw)
        if (note.isBlank() || note.codePointCount(0, note.length) > LESSON_LIMIT ||
            "\n$note\n" in "\n$instructions\n") null
        else normalizedProjectInstructions(if (instructions.isEmpty()) note else "$instructions\n\n$note")
    } catch (_: IllegalArgumentException) { null }
}
