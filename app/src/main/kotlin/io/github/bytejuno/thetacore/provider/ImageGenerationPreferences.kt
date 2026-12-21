package io.github.bytejuno.thetacore.provider

import android.content.Context
import io.github.bytejuno.thetacore.agent.provider.openai.ImageGenerationOptions

internal val IMAGE_ASPECT_RATIOS = listOf("1:1", "16:9", "9:16", "4:3", "3:4")
internal val IMAGE_RESOLUTIONS = listOf("1K", "2K", "4K")

internal data class ImageGenerationPreferences(
    val aspectRatio: String? = null,
    val resolution: String? = null,
) {
    init {
        require(aspectRatio == null || aspectRatio in ImageGenerationOptions.SUPPORTED_ASPECT_RATIOS)
        require(resolution == null || resolution in ImageGenerationOptions.SUPPORTED_RESOLUTIONS)
    }

    fun toOptions(): ImageGenerationOptions = ImageGenerationOptions(aspectRatio, resolution)
    fun summaryOptions(): String = listOfNotNull(aspectRatio, resolution).joinToString(" / ")
}

/** Stores default image generation parameters; credentials and model catalogs stay in OpenAiSettingsStore. */
internal class ImageGenerationPreferenceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("image_generation_preferences", Context.MODE_PRIVATE)

    @Synchronized fun read(): ImageGenerationPreferences {
        val aspect = prefs.getString("aspectRatio", null)?.takeIf { it in ImageGenerationOptions.SUPPORTED_ASPECT_RATIOS }
        val resolution = prefs.getString("resolution", null)?.takeIf { it in ImageGenerationOptions.SUPPORTED_RESOLUTIONS }
        return ImageGenerationPreferences(aspectRatio = aspect, resolution = resolution)
    }

    @Suppress("UseKtx")
    @Synchronized fun write(value: ImageGenerationPreferences) {
        check(
            prefs.edit()
                .putString("aspectRatio", value.aspectRatio)
                .putString("resolution", value.resolution)
                .commit(),
        )
    }
}
