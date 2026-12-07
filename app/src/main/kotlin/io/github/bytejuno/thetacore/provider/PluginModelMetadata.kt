package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.sdk.protocol.ModelInfo
import io.github.bytejuno.thetacore.sdk.protocol.modelInfo
import io.github.bytejuno.thetacore.sdk.protocol.toolSupport

/** Called only inside an admitted plugin worker. SDK interfaces/collections may execute plugin code. */
internal fun freezePluginModels(source: List<ModelInfo>): List<ModelInfo> {
    val models = linkedMapOf<String, ModelInfo>()
    var count = 0
    for (info in source) {
        require(++count <= 1024) { "Too many plugin models" }
        val id = info.id
        val frozen = modelInfo(id) {
            displayName = info.displayName.take(512)
            contextWindow = info.contextWindow?.also { require(it > 0) }
            maxOutputTokens = info.maxOutputTokens?.also { require(it > 0) }
            reasoningLevels = info.reasoningLevels?.let { levels ->
                val copy = ArrayList<String>()
                for (level in levels) {
                    require(copy.size < 16 && level.matches(Regex("[A-Za-z0-9_-]{1,64}")) && level !in copy)
                    copy += level
                }
                copy
            }
            defaultReasoningLevel = info.defaultReasoningLevel?.also {
                require(it.matches(Regex("[A-Za-z0-9_-]{1,64}")))
            }
            inputKinds = info.inputKinds?.toSet()
            outputKinds = info.outputKinds?.toSet()
            tools = info.tools?.let { support ->
                toolSupport(support.supported) {
                    parallel = support.parallel
                    forcedChoice = support.forcedChoice
                    schemaProfile = support.schemaProfile
                    maxTools = support.maxTools?.also { require(it >= 0) }
                    maxNameLength = support.maxNameLength?.also { require(it > 0) }
                    mediaInResults = support.mediaInResults
                }
            }
            promptCache = info.promptCache
            structuredOutput = info.structuredOutput
        }
        models.putIfAbsent(id, frozen)
    }
    return java.util.Collections.unmodifiableList(ArrayList(models.values))
}
