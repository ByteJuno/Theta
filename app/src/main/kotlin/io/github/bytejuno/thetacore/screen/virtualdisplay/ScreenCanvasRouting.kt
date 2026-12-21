package io.github.bytejuno.thetacore.screen.virtualdisplay

import java.util.Locale

internal enum class RequestedDisplay(val wire: String) {
    AUTO("auto"),
    VIRTUAL("virtual"),
    MAIN("main");

    companion object {
        fun parse(raw: String?): RequestedDisplay? = when (raw?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
            "", "auto" -> AUTO
            "virtual", "background" -> VIRTUAL
            "main", "foreground", "physical" -> MAIN
            else -> null
        }
    }
}

internal data class CanvasRoutingDecision(
    val useVirtual: Boolean,
    val reason: String,
)

private val MAIN_ONLY_PACKAGES = setOf(
    "android",
    "com.android.systemui",
    "com.android.launcher",
    "com.android.launcher3",
    "com.oppo.launcher",
    "com.miui.home",
    "com.bbk.launcher2",
    "com.huawei.android.launcher",
    "com.sec.android.app.launcher",
    "com.google.android.apps.nexuslauncher",
)

/**
 * Pure spatial routing policy between the background virtual display and physical Display 0.
 *
 * - Explicit `main` always routes to Display 0 (caller gates interactive confirmation).
 * - Own app, launchers, and SystemUI always stay on Display 0.
 * - Auto mode stays on Display 0 when the target app is already visible in the user's foreground
 *   or when the current run already switched to Display 0.
 */
internal fun decideCanvasRoute(
    virtualPreferred: Boolean,
    requested: RequestedDisplay,
    stickyOverride: RequestedDisplay?,
    targetPackage: String?,
    mainForegroundPackage: String?,
    ownPackage: String,
): CanvasRoutingDecision {
    if (requested == RequestedDisplay.MAIN) {
        return CanvasRoutingDecision(useVirtual = false, reason = "requested_main")
    }
    val target = targetPackage?.trim().orEmpty()
    val mainOnly = target.isNotEmpty() && (target == ownPackage || target in MAIN_ONLY_PACKAGES)
    if (requested == RequestedDisplay.VIRTUAL) {
        return if (mainOnly) CanvasRoutingDecision(useVirtual = false, reason = "main_only_package")
        else CanvasRoutingDecision(useVirtual = true, reason = "requested_virtual")
    }
    if (!virtualPreferred) {
        return CanvasRoutingDecision(useVirtual = false, reason = "virtual_disabled")
    }
    if (stickyOverride == RequestedDisplay.MAIN && target.isEmpty()) {
        return CanvasRoutingDecision(useVirtual = false, reason = "sticky_main")
    }
    if (mainOnly) {
        return CanvasRoutingDecision(useVirtual = false, reason = "main_only_package")
    }
    val mainFg = mainForegroundPackage?.trim().orEmpty()
    if (target.isNotEmpty() && mainFg.isNotEmpty() && target == mainFg) {
        return CanvasRoutingDecision(useVirtual = false, reason = "already_on_main")
    }
    if (stickyOverride == RequestedDisplay.MAIN) {
        return CanvasRoutingDecision(useVirtual = false, reason = "sticky_main")
    }
    return CanvasRoutingDecision(useVirtual = true, reason = "auto_virtual")
}
