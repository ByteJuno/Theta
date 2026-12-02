package io.github.bytejuno.thetacore.agent.ledger

import io.github.bytejuno.thetacore.agent.run.HistoryCodec

const val SESSION_GROUP_LIMIT = 50
data class SessionGroup(val id: String, val name: String, val sortOrder: Int, val createdAt: Long)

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
