package io.github.bytejuno.thetacore.screen.virtualdisplay

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*

internal const val PRESENT_TO_USER_KEY = "host/present_to_user"

/**
 * Seamlessly moves the active app task from the background virtual display onto Display 0
 * (via ActivityTaskManager.moveRootTaskToDisplay when supported, falling back to launching
 * the package on Display 0) and switches the current run's active canvas to main.
 */
internal class PresentToUserTool(
    private val session: VirtualDisplaySession,
    private val markRunOnMain: (String) -> Unit,
    private val launchOnMain: (String) -> Boolean,
    private val routes: ScreenControlRoutes = VirtualDisplayRuntime.controlRoutes,
) : Tool {
    override val id = "present_to_user"
    override val spec = ToolSpec(
        name = id,
        description = "Seamlessly move the active app task from the background virtual display onto the physical main screen (Display 0), preserving its current page state, and switch this run's active canvas to main. Call this when reaching a checkout, QR code, login, OTP/captcha, FLAG_SECURE screen, or page that requires the user's direct viewing or takeover. Also call when the page is already on the main display and should remain open for the user instead of returning to chat. Do not call for pure background queries.",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            putJsonObject("properties") {
                putJsonObject("reason") {
                    put("type", "string")
                    put("maxLength", 240)
                }
            }
            putJsonArray("required") {}
        },
        risk = ToolRisk.DEVICE_CONTROL,
        exclusiveResource = "screen",
        parallelSafe = false,
        timeoutMs = 20_000,
    )

    override suspend fun call(args: JsonObject, env: ToolEnv): ToolResult {
        require(args.keys.all { it == "reason" }) { "Unsupported argument for present_to_user" }
        val reason = args["reason"]?.let { element ->
            val primitive = element as? JsonPrimitive ?: error("Invalid reason")
            require(primitive.isString) { "reason must be a string" }
            val text = primitive.content
            require(text.length <= 240 && '\u0000' !in text) { "Invalid reason length or content" }
            text.trim()
        }.orEmpty()

        if (env.unattended) {
            return ToolResult(
                text = "present_to_user is unavailable during unattended scheduled runs.",
                structured = buildJsonObject {
                    put("ok", false)
                    put("code", "UNATTENDED_FORBIDDEN")
                },
                isError = true,
                effect = ToolEffect.NONE,
            )
        }

        // A request to leave the UI with the user also applies if it is already
        // on the physical display, or the transport cannot confirm the move.
        routes.handOffToUser(env.runId)
        if (session.state.value.displayId == null) {
            return ToolResult(
                text = "Already on the main screen (Display 0).",
                structured = buildJsonObject {
                    put("ok", true)
                    put("canvas", "main")
                    put("displayId", 0)
                    put("presented", true)
                    put("alreadyOnMain", true)
                    put("method", "already_on_main")
                    if (reason.isNotEmpty()) put("reason", reason)
                },
                effect = ToolEffect.NONE,
            )
        }

        val admission = routes.beginAction(env.runId, writes = true) ?: return screenHandoffResult()
        return try {
            present(env, reason, admission)
        } finally {
            routes.endAction(admission)
        }
    }

    private suspend fun present(env: ToolEnv, reason: String, admission: ScreenControlRoutes.Action): ToolResult {
        val outcome = session.presentToMain(env.runId)
        if (outcome.unknown) return ToolResult(
            text = "Move outcome unknown. Do not retry or relaunch; ask the user to verify the main screen.",
            structured = buildJsonObject { put("ok", false); put("code", outcome.code) },
            isError = true,
            effect = ToolEffect.UNKNOWN,
        )
        if (outcome.moved) {
            markRunOnMain(env.runId)
            return ToolResult(
                text = "Moved the background app seamlessly to the main screen (Display 0).",
                structured = buildJsonObject {
                    put("ok", true)
                    put("canvas", "main")
                    put("displayId", 0)
                    put("presented", true)
                    put("method", "move_root_task")
                    outcome.packageName?.let { put("packageName", it) }
                    outcome.taskId?.let { put("taskId", it) }
                    if (reason.isNotEmpty()) put("reason", reason)
                },
                effect = ToolEffect.APPLIED,
            )
        }

        if (!routes.canDispatch(env.runId, true, admission)) return screenHandoffResult()
        if (!outcome.packageName.isNullOrBlank() && launchOnMain(outcome.packageName)) {
            markRunOnMain(env.runId)
            return ToolResult(
                text = "Closed the background display and opened the app on the main screen (Display 0).",
                structured = buildJsonObject {
                    put("ok", true)
                    put("canvas", "main")
                    put("displayId", 0)
                    put("presented", true)
                    put("method", "launch_fallback")
                    put("packageName", outcome.packageName)
                    put("code", outcome.code)
                    if (reason.isNotEmpty()) put("reason", reason)
                },
                effect = ToolEffect.APPLIED,
            )
        }

        return ToolResult(
            text = "Could not move the background app to the main screen (${outcome.code}). Ask the user to open it manually.",
            structured = buildJsonObject {
                put("ok", false)
                put("presented", false)
                put("code", outcome.code)
                outcome.packageName?.let { put("packageName", it) }
                if (reason.isNotEmpty()) put("reason", reason)
            },
            isError = true,
            effect = ToolEffect.NONE,
        )
    }
}
