package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.ComposerAction

/** Extension ids are unique within a plugin, not across all installed plugins. */
internal data class BoundComposerAction(val pluginId: String, val action: ComposerAction) {
    val key: String get() = "${pluginId.length}:$pluginId:${action.id}"
}
