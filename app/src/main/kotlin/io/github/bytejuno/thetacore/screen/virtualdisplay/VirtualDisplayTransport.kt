package io.github.bytejuno.thetacore.screen.virtualdisplay

import kotlinx.serialization.json.JsonObject

/** Opening is explicit work, never a readiness probe. Close joins actual privileged cleanup. */
internal interface VirtualDisplayTransport {
    val ready: Boolean
    suspend fun open(): VirtualDisplayConnection
}

internal interface VirtualDisplayConnection {
    suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?): JsonObject
    fun requestStop()
    suspend fun close()
}

internal class VirtualDisplayFailure(val code: String, val mayHaveExecuted: Boolean = false,
    val priorWriteApplied: Boolean = false, val connectionUsable: Boolean = false) : Exception(code)
