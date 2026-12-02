package io.github.bytejuno.thetacore.sdk

import androidx.compose.runtime.Composable

/** Summary entry rendered inside a plugin-contributed session group in Theta's main drawer. */
data class ExternalSessionItem(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val badge: String = "",
    val attention: Boolean = false,
    val active: Boolean = false,
)

/**
 * Optional plugin extension contributing a dedicated external session group to Theta's main drawer
 * (for example remote coding-agent hubs such as HAPI).
 */
interface ExternalSessionGroup : Extension {
    val groupTitle: String

    /** Called on an IO dispatcher when the drawer opens or refreshes. */
    suspend fun loadSessions(): List<ExternalSessionItem>

    /** Full-screen detail/chat view opened when the user selects a session from this group. */
    @Composable
    fun SessionDetail(sessionId: String, onBack: () -> Unit)
}
