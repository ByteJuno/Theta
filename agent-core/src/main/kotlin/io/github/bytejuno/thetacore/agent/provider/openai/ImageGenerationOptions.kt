package io.github.bytejuno.thetacore.agent.provider.openai

/** Wire-neutral options shared by native and OpenAI-compatible image adapters. */
data class ImageGenerationOptions(
    val aspectRatio: String? = null,
    val resolution: String? = null,
    val referenceImages: List<ByteArray> = emptyList(),
) {
    init {
        require(aspectRatio == null || aspectRatio in SUPPORTED_ASPECT_RATIOS)
        require(resolution == null || resolution in SUPPORTED_RESOLUTIONS)
        require(referenceImages.size <= ImageLimits.PER_MESSAGE)
        referenceImages.forEach { require(it.size in 1..ImageLimits.BYTES) }
    }

    companion object {
        val COMMON_ASPECT_RATIOS = listOf("1:1", "16:9", "9:16", "4:3", "3:4")
        val SUPPORTED_ASPECT_RATIOS = COMMON_ASPECT_RATIOS.toSet() + setOf("3:2", "2:3")
        val SUPPORTED_RESOLUTIONS = setOf("1K", "2K", "4K")
    }
}
