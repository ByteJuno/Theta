package io.github.bytejuno.thetacore.voice

import kotlinx.coroutines.*

internal class DictationProofreader(
    val scope: CoroutineScope,
    val active: () -> Boolean,
    val accept: (DictatedText) -> Unit,
    private val request: suspend (String) -> String,
) {
    suspend fun refine(words: String): String {
        val input = words.trim()
        return try {
            withTimeoutOrNull(8_000) {
                val response = request(correctionRequest(input))
                ensureActive()
                val text = checkedCorrection(input, response)
                if (text == "null" || text.startsWith('/') && !input.startsWith('/')) words else text
            } ?: words
        } catch (cancel: CancellationException) {
            currentCoroutineContext().ensureActive()
            words
        } catch (_: Exception) {
            words
        }
    }
}
