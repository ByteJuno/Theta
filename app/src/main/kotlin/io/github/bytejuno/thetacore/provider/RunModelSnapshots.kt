package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot

/** Memory-only run configuration. Released with the tool catalog after actual worker exit. */
internal class RunModelSnapshots {
    private val images = mutableMapOf<String, OpenAiRunSnapshot?>()
    private val visualRuns = mutableSetOf<String>()
    @Synchronized fun bind(runId: String, snapshot: OpenAiRunSnapshot) {
        images[runId] = snapshot.imageSnapshot
        // Use the active chat model, independent of the configured image generator.
        if (snapshot.protocol != "plugin" && snapshot.settings.compat.supportsImageInput) visualRuns.add(runId)
        else visualRuns.remove(runId)
    }
    @Synchronized fun supportsScreenImages(runId: String): Boolean = runId in visualRuns
    @Synchronized fun release(runId: String) {
        images.remove(runId)
        visualRuns.remove(runId)
    }
    // Secrets are memory-only: after a cold restart the original binding cannot be
    // recovered safely. Never substitute the current provider for an admitted call.
    @Synchronized fun image(runId: String): OpenAiRunSnapshot = images[runId]
            ?: throw ProviderSettingsException(ProviderSettingsException.Failure.NOT_CONFIGURED)
}
