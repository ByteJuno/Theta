package io.github.bytejuno.thetacore.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Message
import io.github.bytejuno.thetacore.chat.markdown.MAX_MARKDOWN_CHARS
import io.github.bytejuno.thetacore.chat.markdown.MarkdownBlock
import io.github.bytejuno.thetacore.chat.markdown.MarkdownParser

internal fun spokenReply(message: Message, codeLabel: String): String {
    fun render(block: MarkdownBlock): String = when (block) {
        is MarkdownBlock.Paragraph -> block.runs.joinToString("") { it.text }
        is MarkdownBlock.Code -> codeLabel
        is MarkdownBlock.Math -> block.source
        is MarkdownBlock.ListEntry -> block.blocks.joinToString("\n", transform = ::render)
        is MarkdownBlock.Quote -> block.blocks.joinToString("\n", transform = ::render)
        is MarkdownBlock.Table -> buildList {
            if (block.headers.isNotEmpty()) add(block.headers.joinToString(", ") { c -> c.runs.joinToString("") { it.text } })
            block.rows.forEach { row -> add(row.joinToString(", ") { c -> c.runs.joinToString("") { it.text } }) }
        }.joinToString("\n")
        MarkdownBlock.Rule -> ""
    }
    val parts = message.parts.filterIsInstance<ContentPart.Text>()
    if (parts.sumOf { it.text.length.toLong() } + parts.size - 1 > MAX_MARKDOWN_CHARS) return ""
    return buildList {
        for (part in parts) {
            val document = MarkdownParser.parse(part.text)
            if (document.plainFallback) return ""
            document.blocks.mapTo(this, ::render)
        }
    }.joinToString("\n").trim()
}

internal interface SpeechOutput {
    val error: Int? get() = null
    fun speak(text: String, rate: Float, finished: (Boolean) -> Unit)
    fun close()
}

internal class ReplyReader(private val create: () -> SpeechOutput) {
    private var output: SpeechOutput? = null
    var current by mutableStateOf<Any?>(null, referentialEqualityPolicy())
        private set
    var failed by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set

    fun toggle(key: Any, text: String, rate: Float) {
        val same = key === current
        close()
        if (same) return
        if (text.isBlank()) { failed = true; return }
        try {
            val engine = create()
            output = engine
            current = key
            engine.speak(text, rate) { success ->
                if (output === engine) {
                    val reason = engine.error
                    close()
                    failed = !success
                    error = if (success) null else reason
                }
            }
        } catch (failure: VoiceFailure) { close(); failed = true; error = failure.resource }
        catch (_: RuntimeException) { close(); failed = true }
    }

    fun close() {
        val engine = output
        output = null
        current = null
        failed = false
        error = null
        engine?.close()
    }
}

internal class AndroidSpeechOutput(private val context: Context) : SpeechOutput {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null

    override fun speak(text: String, rate: Float, finished: (Boolean) -> Unit) {
        tts = TextToSpeech(context) { status ->
            main.post {
                val engine = tts ?: return@post
                if (status != TextToSpeech.SUCCESS || engine.setSpeechRate(rate) == TextToSpeech.ERROR) {
                    finished(false)
                    return@post
                }
                val limit = TextToSpeech.getMaxSpeechInputLength()
                var start = 0
                fun next() {
                    if (tts == null) return
                    if (start == text.length) { finished(true); return }
                    var end = minOf(start + limit, text.length)
                    if (end < text.length && text[end - 1].isHighSurrogate()) end--
                    val chunk = text.substring(start, end)
                    start = end
                    if (engine.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, start.toString()) == TextToSpeech.ERROR)
                        finished(false)
                }
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) { main.post { if (utteranceId == start.toString()) next() } }
                    @Deprecated("Android callback")
                    override fun onError(utteranceId: String?) { main.post { if (tts != null) finished(false) } }
                })
                next()
            }
        }
    }

    override fun close() {
        val engine = tts
        tts = null
        engine?.stop()
        engine?.shutdown()
    }
}
