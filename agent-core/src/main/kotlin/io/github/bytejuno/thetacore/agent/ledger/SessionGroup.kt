package io.github.bytejuno.thetacore.agent.ledger

import io.github.bytejuno.thetacore.agent.run.HistoryCodec

const val SESSION_GROUP_LIMIT = 50
const val PROJECT_INSTRUCTIONS_LIMIT = 4000
data class SessionGroup(
    val id: String, val name: String, val sortOrder: Int, val createdAt: Long,
    val instructions: String = "",
    val workingDirectory: String = "",
)

internal fun validateProjectDirectory(path: String) {
    require(path.length <= 4096 && path.none { it.isISOControl() })
    HistoryCodec.requireUtf8(path)
    require(path.isEmpty() || java.io.File(path).isAbsolute)
}

fun normalizedProjectInstructions(raw: String): String {
    val value = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
    require(value.codePointCount(0, value.length) <= PROJECT_INSTRUCTIONS_LIMIT)
    HistoryCodec.requireUtf8(value)
    require(value.none { it.isISOControl() && it != '\n' && it != '\t' })
    return value
}

sealed interface SessionGroupFilter {
    data object All : SessionGroupFilter
    data object Ungrouped : SessionGroupFilter
    data class Group(val groupId: String) : SessionGroupFilter
}

fun normalizedSessionGroupName(name: String): String {
    val value = name.trim()
    require(value.isNotBlank() && value.codePointCount(0, value.length) <= 48)
    HistoryCodec.requireUtf8(value)
    require(value.codePoints().noneMatch {
        Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() && it !in 0x200c..0x200d
    })
    return value
}
