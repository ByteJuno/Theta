package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.chat.sharedTargetWithMediaFactory

internal fun createSdkSessionBridge(app: ThetaApplication) = HostSessionBridge(
    serviceProvider = app::hostTools,
    blobStore = app.plugins.blobStore,
    resolveSnapshot = { provider, model -> resolveModelSnapshot(provider, model, app.plugins.modelProviders, app.providerSettings) },
    targetForSnapshot = sharedTargetWithMediaFactory(app.modelTransport),
    hooksProvider = { app.plugins.agentHooks },
    sendToSession = { session, text, blobs -> app.chat.sdkSessions.send(session, text, blobs) },
    templateLookup = { id -> app.plugins.activeSubagentTemplates().singleOrNull { it.id == id }?.template },
    usageLedger = app.usageLedger,
)
