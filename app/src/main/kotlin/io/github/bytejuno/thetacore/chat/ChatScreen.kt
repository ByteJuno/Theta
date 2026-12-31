package io.github.bytejuno.thetacore.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.bytejuno.thetacore.ThetaApplication

internal val LocalMemoryNoticeContent = staticCompositionLocalOf<@Composable () -> Unit> { {} }

@Composable
internal fun ChatScreen(
    host: ThetaApplication,
    drafts: ChatComposerDrafts,
    resumed: Boolean = true,
    onOpenExternalSession: (io.github.bytejuno.thetacore.sdk.ExternalSessionGroup, String) -> Unit = { _, _ -> },
    wakeupRequest: io.github.bytejuno.thetacore.entry.WakeupRequest? = null,
    onWakeupConsumed: () -> Unit = {},
    onPlugins: () -> Unit,
    onPluginsData: (() -> Unit)? = null,
    onDiscoverMagpie: (() -> Unit)? = null,
    onOpenPluginPage: ((io.github.bytejuno.thetacore.sdk.SettingsPage) -> Unit)? = null,
    remote: RemoteRoute? = null,
) = ChatRoute(
    host,
    drafts,
    resumed,
    onOpenExternalSession = onOpenExternalSession, remote = remote,
    wakeupRequest = wakeupRequest,
    onWakeupConsumed = onWakeupConsumed,
    onPlugins = onPlugins,
    onPluginsData = onPluginsData,
    onDiscoverMagpie = onDiscoverMagpie,
    onOpenPluginPage = onOpenPluginPage,
)
