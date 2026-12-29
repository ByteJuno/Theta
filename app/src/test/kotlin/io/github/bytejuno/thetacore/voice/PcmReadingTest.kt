package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.voice.VoiceEngineMode.*
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PcmReadingTest {
    private val v3 = """{"event":"final","is_final":true,"reason":"TTS_STREAM_FINAL_REASON_CLOSED"}"""
    private val modes = listOf(QWEN_FLASH, MIMO, DEEPSEEK, DOUBAO_TTS, DOUBAO_TTS_V3)

    @Test fun readingAndInputHaveSeparateProfilesAndVoices() {
        val drafts = VoiceDrafts(VoiceService.READING, VoiceServiceState(), emptyMap())
        for (mode in modes) {
            drafts.select(mode)
            val config = drafts.current.config.value.normalized()
            assertEquals(mode, config.ttsEngine)
            assertEquals(SYSTEM, config.asrEngine)
            assertEquals("", drafts.current.key.value)
            drafts.current.key.value = mode.name
            assertTrue(builtInVoices(config).any { it.id == config.ttsVoice })
            assertTrue(speechChunks("a".repeat(650), mode).all { it.length <= 400 })
        }
        for (mode in modes) {
            drafts.select(mode)
            assertEquals(mode.name, drafts.current.key.value)
        }
        assertThrows(VoiceFailure::class.java) { defaultReadingConfig(DOUBAO_TTS_V3).copy(ttsVoice = "../other").normalized() }
        assertThrows(VoiceFailure::class.java) { defaultReadingConfig(DOUBAO_TTS).copy(ttsModel = "bad model").normalized() }
    }

    private fun synthesize(mode: VoiceEngineMode, response: String, mime: String = "application/json",
        config: OpenAiVoiceConfig = defaultReadingConfig(mode), verify: (RecordedRequest, JSONObject) -> Unit = { _, _ -> }) {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", mime).body(response).build())
            val auth = VoiceCredentials(config.copy(baseUrl = server.url("/v1").toString()), "test-key")
            val bytes = runBlocking { OpenAiVoiceClient().speech(auth, "你好", 1f) }
            assertArrayEquals(monoPcmWav("ABCD".toByteArray(), 24000), bytes)
            val request = server.takeRequest()
            assertFalse(request.url.toString().contains("test-key"))
            verify(request, JSONObject(request.body!!.utf8()))
        }
    }

    @Test fun qwenMergesMultilineEventsAndCompletesWithoutTrailingNewline() {
        val events = """: keepalive
data: {"output":
data: {"audio":{"data":"QUI="}}}

data: {"output":{"audio":{"data":"Q0Q="},"finish_reason":"stop"}}"""
        synthesize(QWEN_FLASH, events, "text/event-stream") { req, body ->
            assertEquals("/v1/services/aigc/multimodal-generation/generation", req.url.encodedPath)
            assertEquals("enable", req.headers["X-DashScope-SSE"])
            assertEquals("Bearer test-key", req.headers["Authorization"])
            assertEquals("Cherry", body.getJSONObject("input").getString("voice"))
        }
    }

    @Test fun mimoKeepsStyleSeparateAndRequiresSuccessfulEnd() {
        val events = """data: {"choices":[{"delta":{"audio":{"data":"QUJDRA=="}}}]}

data: {"choices":[{"finish_reason":"stop"}]}

data: [DONE]
"""
        synthesize(MIMO, events, "text/event-stream", defaultReadingConfig(MIMO).copy(style = "轻柔")) { req, body ->
            assertEquals("/v1/chat/completions", req.url.encodedPath)
            val messages = body.getJSONArray("messages")
            assertEquals("轻柔", messages.getJSONObject(0).getString("content"))
            assertEquals("assistant", messages.getJSONObject(1).getString("role"))
            assertEquals("你好", messages.getJSONObject(1).getString("content"))
        }
    }

    @Test fun doubao2UsesResourceHeaderAndJsonLines() {
        synthesize(DOUBAO_TTS, """{"code":0,"data":"QUJDRA=="}
{"code":20000000}""") { req, body ->
            assertEquals("/v1/tts/unidirectional", req.url.encodedPath)
            assertEquals("test-key", req.headers["X-Api-Key"])
            assertNull(req.headers["Authorization"])
            assertEquals("seed-tts-2.0", req.headers["X-Api-Resource-Id"])
            assertEquals("你好", body.getJSONObject("req_params").getString("text"))
        }
    }

    @Test fun doubao3UsesVoicePathAndSeparateCredentialHeader() {
        synthesize(DOUBAO_TTS_V3, """{"event":"ready"}
{"event":"audio","audio":"QUJDRA=="}
$v3""") { req, body ->
            assertEquals("/v1/text-to-speech/multi_female_tuanzi_v3_uranus_bigtts/streaming", req.url.encodedPath)
            assertEquals("test-key", req.headers["X-Api-Key"])
            assertNull(req.headers["X-Api-Resource-Id"])
            assertNull(req.headers["Authorization"])
            assertEquals("doubao-seed-tts-3.0", body.getString("model_id"))
        }
    }

    @Test fun deepSeekReadsBinaryPcm() {
        synthesize(DEEPSEEK, "ABCD", "application/octet-stream") { req, body ->
            assertEquals("/v1/tools/tts", req.url.encodedPath)
            assertEquals("stella", body.getString("voice_id"))
            assertTrue(body.getBoolean("filter_markdown"))
            assertFalse(body.has("model"))
        }
    }

    @Test fun rejectsPartialCorruptOrFailedAudioWithoutExposingRemoteText() {
        for ((mode, data) in listOf(
            MIMO to """data: {"choices":[{"finish_reason":"length"}]}""",
            QWEN_FLASH to """data: {"output":{"audio":{"data":"QQ=="}}}""",
            DOUBAO_TTS to """{"code":20000000,"data":"QQ=="}""",
            DOUBAO_TTS to """{"code":20000000,"data":"!"}""",
            DOUBAO_TTS_V3 to """{"event":"error","message":"private"}""",
            DOUBAO_TTS_V3 to v3,
            DEEPSEEK to """{"error":"private"}"""
        )) {
            val failure = assertThrows(VoiceFailure::class.java) { synthesize(mode, data) }
            assertEquals(R.string.voice_remote_failed, failure.resource)
            assertFalse(failure.toString().contains("private"))
        }
    }
}
