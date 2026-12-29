package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.screen.virtualdisplay.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface RootMainInputOutcome {
    data class Handled(val reply: ScreenReply) : RootMainInputOutcome
    data object FallbackToShell : RootMainInputOutcome
}

/**
 * Persistent Display 0 Root input channel reusing [VirtualDisplayDaemon] (`init_main`) and
 * [VirtualDisplayInput] over a supervised `su` + `app_process` pipe.
 *
 * Eliminates per-action `su` fork latency (~250-500ms -> ~15ms) while preserving strict
 * write-safety:
 * - Probes liveness (`ping` / `init_main`, both non-write) before reusing an existing daemon,
 *   so an idle-expired or LMK-killed daemon reconnects cleanly without false `UNKNOWN`.
 * - Falls back to [RootScreenBackend]'s `RootBridge` shell path ONLY when no action started
 *   (`started == false`, unsupported ROM signature, or connection failed before write).
 * - Never retries or falls back after a write starts (`ToolEffect.UNKNOWN`), and always joins
 *   underlying process cleanup on cancellation.
 */
internal class RootMainScreenClient(
    private val transport: VirtualDisplayTransport,
    private val resolveLaunchComponent: (String) -> String?,
    private val actionSentText: () -> String,
    private val appMissingText: () -> String,
    private val actionUnknownText: () -> String,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val idleMs: Long = 180_000L,
) {
    private val gate = Mutex()
    private var connection: VirtualDisplayConnection? = null
    private var initializedSize: VirtualDisplaySize? = null
    private var idleJob: Job? = null
    private val daemonUnsupported = AtomicBoolean(false)

    suspend fun tryExecute(action: ScreenAction): RootMainInputOutcome {
        if (action.name !in SUPPORTED_ACTIONS) return RootMainInputOutcome.FallbackToShell
        if (daemonUnsupported.get()) return RootMainInputOutcome.FallbackToShell
        val size = runCatching { VirtualDisplaySize(action.displayWidth, action.displayHeight) }.getOrNull()
            ?: return RootMainInputOutcome.FallbackToShell
        val prepared = runCatching { prepareCommand(action, size) }.getOrNull()
            ?: return RootMainInputOutcome.FallbackToShell
        if (prepared is PreparedCommand.Immediate) return prepared.outcome
        val command = (prepared as PreparedCommand.Send).command
        if (runCatching { VirtualDisplayProtocol.encode(command, size) }.isFailure) {
            return RootMainInputOutcome.FallbackToShell
        }

        return gate.withLock {
            idleJob?.cancel()
            idleJob = null
            if (!transport.ready || daemonUnsupported.get()) {
                closeLocked()
                return@withLock RootMainInputOutcome.FallbackToShell
            }
            try {
                val active = ensureConnectionLocked(size)
                    ?: return@withLock RootMainInputOutcome.FallbackToShell
                val reply = try {
                    active.exchange(command, size)
                } catch (cancelled: CancellationException) {
                    withContext(NonCancellable) { closeLocked() }
                    throw cancelled
                } catch (failure: VirtualDisplayFailure) {
                    withContext(NonCancellable) { closeLocked() }
                    return@withLock if (!failure.mayHaveExecuted) RootMainInputOutcome.FallbackToShell
                    else RootMainInputOutcome.Handled(unknownReply())
                } catch (_: Throwable) {
                    withContext(NonCancellable) { closeLocked() }
                    return@withLock RootMainInputOutcome.Handled(unknownReply())
                }

                if (reply["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                    return@withLock RootMainInputOutcome.Handled(ScreenReply(successResult(action)))
                }

                val code = reply["code"]?.jsonPrimitive?.contentOrNull
                val started = reply["started"]?.jsonPrimitive?.booleanOrNull
                val broken = code == null || code in BROKEN_SESSION_CODES
                if (started == false) {
                    if (code in PERMANENT_UNSUPPORTED_CODES) {
                        daemonUnsupported.set(true)
                        closeLocked()
                    } else if (broken) {
                        closeLocked()
                    }
                    return@withLock RootMainInputOutcome.FallbackToShell
                }
                if (broken) closeLocked()
                RootMainInputOutcome.Handled(unknownReply())
            } finally {
                val expected = connection
                if (expected != null) {
                    idleJob = scope.launch {
                        delay(idleMs)
                        gate.withLock { closeLocked(expected) }
                    }
                }
            }
        }
    }

    suspend fun close() {
        gate.withLock { closeLocked() }
    }

    private suspend fun ensureConnectionLocked(size: VirtualDisplaySize): VirtualDisplayConnection? {
        connection?.let { existing ->
            val probe = if (initializedSize != size) initMainCommand(size) else VirtualDisplayCommand("ping")
            val alive = try {
                val reply = existing.exchange(probe, size)
                reply["ok"]?.jsonPrimitive?.booleanOrNull == true &&
                    reply["displayId"]?.jsonPrimitive?.intOrNull == 0
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { closeLocked() }
                throw cancelled
            } catch (_: Throwable) {
                false
            }
            if (alive) {
                initializedSize = size
                return existing
            }
            closeLocked()
        }

        val opened = try {
            transport.open()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            return null
        }
        connection = opened
        initializedSize = null
        return try {
            currentCoroutineContext().ensureActive()
            val reply = opened.exchange(initMainCommand(size), size)
            if (reply["ok"]?.jsonPrimitive?.booleanOrNull == true &&
                reply["displayId"]?.jsonPrimitive?.intOrNull == 0
            ) {
                initializedSize = size
                opened
            } else {
                val code = reply["code"]?.jsonPrimitive?.contentOrNull
                if (code in PERMANENT_UNSUPPORTED_CODES) daemonUnsupported.set(true)
                closeLocked()
                null
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { closeLocked() }
            throw cancelled
        } catch (_: Throwable) {
            closeLocked()
            null
        }
    }

    private suspend fun closeLocked(expected: VirtualDisplayConnection? = connection) {
        if (connection !== expected) return
        idleJob?.cancel()
        idleJob = null
        val active = connection
        connection = null
        initializedSize = null
        if (active != null) {
            withContext(NonCancellable) {
                try { active.requestStop() } catch (_: Throwable) { }
                try { active.close() } catch (_: Throwable) { }
            }
        }
    }

    private fun prepareCommand(action: ScreenAction, size: VirtualDisplaySize): PreparedCommand {
        val maxX = size.width - 1
        val maxY = size.height - 1
        return when (action.name) {
            "screen_tap", "screen_tap_element" -> PreparedCommand.Send(
                VirtualDisplayCommand(
                    "tap",
                    buildJsonObject {
                        put("x", action.number("x").coerceIn(0, maxX))
                        put("y", action.number("y").coerceIn(0, maxY))
                    },
                ),
            )
            "screen_long_press", "screen_long_press_element" -> PreparedCommand.Send(
                VirtualDisplayCommand(
                    "long_press",
                    buildJsonObject {
                        put("x", action.number("x").coerceIn(0, maxX))
                        put("y", action.number("y").coerceIn(0, maxY))
                        put("durationMs", action.number("durationMs", 800).coerceIn(1, 10_000))
                    },
                ),
            )
            "screen_swipe" -> PreparedCommand.Send(
                VirtualDisplayCommand(
                    "swipe",
                    buildJsonObject {
                        put("x1", action.number("x1").coerceIn(0, maxX))
                        put("y1", action.number("y1").coerceIn(0, maxY))
                        put("x2", action.number("x2").coerceIn(0, maxX))
                        put("y2", action.number("y2").coerceIn(0, maxY))
                        put("durationMs", action.number("durationMs", 400).coerceIn(1, 10_000))
                    },
                ),
            )
            "screen_scroll" -> {
                val area = action.targetBounds ?: ScreenBounds(
                    (size.width * 0.08f).toInt(),
                    (size.height * 0.16f).toInt(),
                    (size.width * 0.92f).toInt(),
                    (size.height * 0.84f).toInt(),
                )
                val amount = action.optionalText("amount") ?: "page"
                val swipe = computeScrollSwipe(area, action.text("direction"), amount)
                val duration = if (amount == "small") 160 else 240
                PreparedCommand.Send(
                    VirtualDisplayCommand(
                        "swipe",
                        buildJsonObject {
                            put("x1", swipe.x1.coerceIn(0, maxX))
                            put("y1", swipe.y1.coerceIn(0, maxY))
                            put("x2", swipe.x2.coerceIn(0, maxX))
                            put("y2", swipe.y2.coerceIn(0, maxY))
                            put("durationMs", duration)
                        },
                    ),
                )
            }
            "screen_key" -> {
                val keyCode = KEY_CODES[action.text("key")]
                    ?: return PreparedCommand.Immediate(RootMainInputOutcome.FallbackToShell)
                PreparedCommand.Send(VirtualDisplayCommand("key", buildJsonObject { put("keyCode", keyCode) }))
            }
            "screen_input_text" -> {
                val text = action.text("text")
                val mode = action.optionalText("mode") ?: "replace"
                val submit = action.boolean("submit", false)
                if (text.isEmpty() && mode == "append" && !submit) {
                    return PreparedCommand.Immediate(
                        RootMainInputOutcome.Handled(ScreenReply(ToolResult(actionSentText(), effect = ToolEffect.NONE))),
                    )
                }
                // Display 0 daemon stays UID 0 to bypass shell-UID INJECT_EVENTS blocks on HyperOS/ColorOS,
                // so non-empty clipboard paste uses RootScreenBackend's ScreenClipboardMain (UID 2000) +
                // UID 0 keyevent. Empty replace/submit needs no clipboard and stays on the fast UID 0 pipe.
                if (text.isNotEmpty()) {
                    return PreparedCommand.Immediate(RootMainInputOutcome.FallbackToShell)
                }
                PreparedCommand.Send(
                    VirtualDisplayCommand(
                        "input_text",
                        buildJsonObject {
                            put("text", text)
                            put("mode", mode)
                            put("submit", submit)
                        },
                    ),
                )
            }
            "app_launch" -> {
                val component = resolveLaunchComponent(action.text("packageName"))
                    ?: return PreparedCommand.Immediate(
                        RootMainInputOutcome.Handled(unavailableScreenReply(appMissingText())),
                    )
                PreparedCommand.Send(VirtualDisplayCommand("launch_app", buildJsonObject { put("component", component) }))
            }
            else -> PreparedCommand.Immediate(RootMainInputOutcome.FallbackToShell)
        }
    }

    private fun successResult(action: ScreenAction): ToolResult = when (action.name) {
        "screen_input_text" -> ToolResult(
            text = actionSentText(),
            structured = buildJsonObject {
                if (action.boolean("submit", false)) put("submitted", JsonPrimitive(true))
            }.takeIf { it.isNotEmpty() },
            effect = ToolEffect.APPLIED,
        )
        else -> ToolResult(actionSentText(), effect = ToolEffect.APPLIED)
    }

    private fun unknownReply() = ScreenReply(
        ToolResult(actionUnknownText(), isError = true, effect = ToolEffect.UNKNOWN),
    )

    private fun initMainCommand(size: VirtualDisplaySize) = VirtualDisplayCommand(
        "init_main",
        buildJsonObject {
            put("width", size.width)
            put("height", size.height)
        },
    )

    private sealed interface PreparedCommand {
        data class Send(val command: VirtualDisplayCommand) : PreparedCommand
        data class Immediate(val outcome: RootMainInputOutcome) : PreparedCommand
    }

    companion object {
        private val SUPPORTED_ACTIONS = setOf(
            "screen_tap",
            "screen_tap_element",
            "screen_long_press",
            "screen_long_press_element",
            "screen_swipe",
            "screen_scroll",
            "screen_key",
            "screen_input_text",
            "app_launch",
        )
        private val KEY_CODES = mapOf("back" to 4, "home" to 3, "recents" to 187, "enter" to 66)
        private val PERMANENT_UNSUPPORTED_CODES = setOf(
            "UNSUPPORTED_ANDROID",
            "UNSUPPORTED_ROM_SIGNATURE",
            "UNSUPPORTED_INPUT_SIGNATURE",
            "UNSUPPORTED_CLIPBOARD_SIGNATURE",
        )
        private val BROKEN_SESSION_CODES = setOf("INVALID_REPLY", "SESSION_STOPPED", "CHANNEL_LOST")
    }
}
