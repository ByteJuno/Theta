package io.github.bytejuno.thetacore.screen

import io.github.bytejuno.thetacore.agent.ledger.FrozenDefinition

/**
 * Generates deterministic, cache-friendly system instructions for Android screen control
 * whenever screen tools are exposed in the active run's frozen tool catalog.
 */
internal object ScreenPrompt {
    private const val GUIDANCE = """<screen_control_guidance>
When automating the Android screen, follow this perception-action protocol:
1. Observe tree first: call screen_observe (default includeTree=true, includeScreenshot=false) to read indexed UI nodes and obtain an observationId.
2. Request visual grounding when needed: if nodes are empty, icon-only, ambiguous, or visual (images, maps, charts, WebView/Canvas), call screen_observe(includeTree=true, includeScreenshot=true, annotate=true) to get a Set-of-Mark screenshot with numbered boxes matching node indices. Use screen_zoom to inspect tiny or dense areas.
3. Prefer element actions over raw coordinates: use screen_tap_element / screen_long_press_element / screen_scroll / screen_input_text with index + observationId from the latest observation.
4. Coordinate spaces: when tapping or swiping from a screenshot, pass coordinateSpace="normalized" (0..999 for both x and y). Use coordinateSpace="screen" only for raw display pixels taken directly from UI node bounds.
5. Use after-action snapshots: successful screen actions automatically wait for UI settle and return an "after" field with a fresh observationId, screenChanged, packageChanged, and compact nodes. Continue directly using after.observationId without making a redundant screen_observe call unless you need more nodes or a screenshot.
6. Break loops on stagnation & track multi-page progress: if after.screenChanged is false (especially stagnantCount >= 2) or scroll reports atBoundary=true, do NOT repeat the exact same action. Re-observe with an annotated screenshot, choose another element, scroll in another direction, or navigate back. Only the most recent tool screenshots remain in active context (older screenshots are omitted), so during multi-page reviews or whenever nodes are empty, briefly record the visited pages and findings in assistant text before your next tool call so you do not lose track or revisit the same screen.
7. Minimize round-trips & batch deterministic steps: pass index + observationId + submit=true directly to screen_input_text in one call instead of splitting tap, type, and enter. When 2–4 consecutive actions are deterministic (e.g. tap a search bar then enter text with submit=true, scroll multiple pages, press back twice, or app_launch followed by screen_wait), combine them in one screen_actions call instead of separate turns. Keep reasoning concise during multi-step screen loops. Prefer app_search over app_list when looking up an app by name.
8. Safety & handover: if a capture reports protectedBlackScreen (FLAG_SECURE) or requires a password, OTP, captcha, or payment confirmation, pause and ask the user to complete that step manually. Never retry an UNKNOWN write outcome without inspecting the screen first.
9. Display target & handoff: screen tools accept display="auto" (default), "virtual", or "main". In "auto" mode, background virtual display is used when enabled, while system apps, Theta itself, or apps already open on the user's main screen stay on Display 0. Pass display="main" to request switching the current run to Display 0 (without asking the user to disable virtual display in Settings), or call present_to_user(reason=...) when a background task reaches a login, OTP, captcha, checkout/QR, FLAG_SECURE page, or final user-facing screen to move the live app task seamlessly onto Display 0. Do not call present_to_user for pure background lookups; pass display="virtual" to return to the background display.
</screen_control_guidance>"""

    fun appendIfScreenToolsPresent(system: String?, definitions: List<FrozenDefinition>): String? {
        val hasScreenTools = definitions.any {
            it.toolKey.startsWith("host/screen_") && it.toolKey != "host/screen_info"
        }
        if (!hasScreenTools) return system
        return if (system.isNullOrBlank()) GUIDANCE else "$system\n\n$GUIDANCE"
    }
}
