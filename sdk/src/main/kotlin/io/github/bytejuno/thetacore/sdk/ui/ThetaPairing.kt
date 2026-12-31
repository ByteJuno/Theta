package io.github.bytejuno.thetacore.sdk.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/** Optional host-owned scanner. No camera frames or clipboard access are granted to plugins. */
interface ThetaPairing {
    /**
     * Validate the code locally and return a credential-free, human-readable destination, or null
     * for an unsupported format. No persistence or network activity until the user confirms.
     */
    @Composable
    fun Actions(enabled: Boolean, preview: (String) -> String?, onConfirm: (String) -> Unit)
}

val LocalThetaPairing = staticCompositionLocalOf<ThetaPairing?> { null }
