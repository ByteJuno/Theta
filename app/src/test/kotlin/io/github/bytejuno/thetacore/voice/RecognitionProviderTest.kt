package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.io.File
import java.util.Base64
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecognitionProviderTest {
    @get:Rule val temp = TemporaryFolder()
    private val qwen = defaultInputConfig(VoiceEngineMode.QWEN_FLASH)
    private val mimo = defaultInputConfig(VoiceEngineMode.MIMO)
    private val input = VoiceService.INPUT
    private val wav = pcmToWav(byteArrayOf(1, 4, 5, 6))
    private val secret = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmSecretCipher("recognition-test") { secret }

    @Test fun shortAudioUsesOnlyTheSelectedOptionsAndAuthenticatesOnce() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = OpenAiVoiceClient()
            for (config in listOf(qwen.copy(asrLanguage = "zh", normalizeNumbers = true, recognitionContext = "科创营"), mimo, qwen)) {
                server.enqueue(MockResponse.Builder().body("""{"choices":[{"finish_reason":"stop","message":{"content":" 结果 "}}]}""").build())
                val auth = VoiceCredentials(config.copy(baseUrl = server.url("/v1").toString()), "test-only")
                assertEquals("结果", client.transcribe(auth, wav))
                val request = server.takeRequest()
                assertEquals("/v1/chat/completions", request.url.encodedPath)
                assertEquals("Bearer test-only", request.headers["Authorization"])
                val json = JSONObject(request.body!!.utf8())
                assertEquals(config.asrModel, json.getString("model"))
                assertFalse(json.getBoolean("stream"))
                val messages = json.getJSONArray("messages")
                val options = json.getJSONObject("asr_options")
                if (config.recognitionContext.isNotEmpty()) {
                    assertEquals("科创营", messages.getJSONObject(0).getString("content"))
                    assertEquals("system", messages.getJSONObject(0).getString("role"))
                    assertTrue(options.getBoolean("enable_itn"))
                    assertEquals("zh", options.getString("language"))
                } else {
                    assertEquals(1, messages.length())
                    if (config == mimo) {
                        assertEquals("auto", options.getString("language"))
                        assertFalse(options.has("enable_itn"))
                    } else assertFalse(options.has("language"))
                }
                val uri = messages.getJSONObject(messages.length() - 1).getJSONArray("content").getJSONObject(0)
                    .getJSONObject("input_audio").getString("data")
                assertEquals("data:audio/wav;base64," + Base64.getEncoder().encodeToString(wav), uri)
            }
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun incompleteMalformedAndRejectedTranscriptsNeverBecomeDrafts() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val auth = VoiceCredentials(mimo.copy(baseUrl = server.url("/api").toString(), noAuth = true), "ignored")
            for (reason in listOf("length", "content_filter", "unknown")) {
                server.enqueue(MockResponse.Builder().body("""{"choices":[{"finish_reason":"$reason","message":{"content":"private"}}]}""").build())
                val error = runCatching { OpenAiVoiceClient().transcribe(auth, wav) }.exceptionOrNull() as VoiceFailure
                assertEquals(if (reason == "length") R.string.dictation_incomplete else R.string.voice_remote_failed, error.resource)
                assertFalse(error.toString().contains("private"))
                assertNull(server.takeRequest().headers["Authorization"])
            }
            server.enqueue(MockResponse.Builder().body("""{"error":{"message":"private"},"choices":[]}""").build())
            assertTrue(runCatching { OpenAiVoiceClient().transcribe(auth, wav) }.exceptionOrNull() is VoiceFailure)
        }
    }

    @Test fun v3EncryptedMigrationKeepsOldSystemInputAndActiveReadingSeparate() {
        val dir = temp.newFolder()
        val record = File(dir, "voice-openai.bin")
        val legacy = """{"version":3,"profiles":{},"input":{"engine":"SYSTEM","apiKey":"old-input","baseUrl":"https://local.example","noAuth":false,"asrLanguage":"zh","asrModel":"custom"},
            "reading":{"engine":"GEMINI","apiKey":"old-reading","baseUrl":"https://server.example","noAuth":false,"ttsModel":"gemini-3.8-flash-tts","ttsVoice":"Puck","style":"friendly"}}"""
        record.writeBytes(cipher.encrypt(legacy.toByteArray()))
        val store = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }
        val old = store.state.value.input.config.copy(asrEngine = VoiceEngineMode.OPENAI_COMPATIBLE)
        assertEquals("old-input", store.preview(old, null, 0, input).token())
        assertThrows(VoiceFailure::class.java) { store.preview(qwen.copy(baseUrl = old.baseUrl), null, 0, input).token() }
        store.save(input, qwen.copy(recognitionContext = "会议室", normalizeNumbers = true), "qwen-only")
        val original = record.readBytes()
        assertEquals("draft", store.preview(mimo, "draft", 1, input).token())
        assertArrayEquals(original, record.readBytes())
        store.save(input, mimo.copy(asrLanguage = "en"), "mimo-only")
        store.save(input, OpenAiVoiceConfig())
        val reopened = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }
        val state = reopened.state.value
        assertEquals(3, state.inputProfiles.size)
        assertEquals("old-input", reopened.preview(old, null, 0, input).token())
        assertEquals("qwen-only", reopened.preview(qwen, null, 0, input).token())
        assertEquals("mimo-only", reopened.preview(mimo, null, 0, input).token())
        assertEquals("old-reading", reopened.credentials(VoiceService.READING).token())
        assertEquals("friendly", state.reading.config.style)
        assertEquals("会议室", state.inputProfiles.getValue(qwen.asrEngine).config.recognitionContext)
        assertTrue(state.inputProfiles.getValue(qwen.asrEngine).config.normalizeNumbers)
        assertEquals(R.string.voice_endpoint_key_changed, assertThrows(VoiceFailure::class.java) {
            reopened.preview(qwen.copy(baseUrl = mimo.baseUrl), null, 0, input)
        }.resource)
        assertEquals(R.string.voice_settings_changed, assertThrows(VoiceFailure::class.java) {
            store.preview(mimo, null, 1, input)
        }.resource)
        assertFalse(record.readText().contains("qwen-only"))
    }

    @Test fun clearingAnInactiveLegacyInputKeyDoesNotArchiveTheRemovedKey() {
        val store = OpenAiVoiceConfigStore(temp.newFolder(), cipher)
        val system = OpenAiVoiceConfig()
        store.save(input, system, "remove-me")
        store.save(input, system, "")
        store.save(input, mimo, "mimo-only")
        val openAI = defaultInputConfig(VoiceEngineMode.OPENAI_COMPATIBLE)
        assertThrows(VoiceFailure::class.java) { store.preview(openAI, null, 3, input).token() }
        assertFalse(store.state.value.inputProfiles.containsKey(VoiceEngineMode.OPENAI_COMPATIBLE))
    }

    @Test fun invalidInputsFailBeforeSendingAndDraftsStayWithTheirOwnProvider() {
        for (invalid in listOf(qwen.copy(recognitionContext = "a".repeat(1001)), mimo.copy(asrLanguage = "fr"),
            qwen.copy(asrEngine = VoiceEngineMode.MINIMAX), mimo.copy(ttsEngine = VoiceEngineMode.QWEN_REALTIME))) {
            assertThrows(VoiceFailure::class.java) { invalid.normalized() }
        }
        val drafts = VoiceDrafts(input, VoiceServiceState(), emptyMap())
        drafts.select(VoiceEngineMode.MIMO)
        drafts.current.key.value = "mimo-temp"
        drafts.select(VoiceEngineMode.QWEN_FLASH)
        assertNull(drafts.current.replacement())
        drafts.select(VoiceEngineMode.MIMO)
        assertEquals("mimo-temp", drafts.current.replacement())
        drafts.select(VoiceEngineMode.SYSTEM)
        assertNull(drafts.current.replacement())
    }

    @Test fun autoProofreadingIsOptInAndStoredPerRemoteRecognitionProfile() {
        assertFalse(qwen.autoProofread)
        assertFalse(OpenAiVoiceConfig(autoProofread = true).normalized().autoProofread)
        val dir = temp.newFolder()
        val store = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }
        store.save(input, qwen.copy(autoProofread = true, reviewTranscript = true), "key")
        store.save(input, mimo, "other")
        val profiles = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }.state.value
        assertFalse(profiles.input.config.autoProofread)
        assertFalse(profiles.reading.config.autoProofread)
        val saved = requireNotNull(profiles.inputProfiles[VoiceEngineMode.QWEN_FLASH]).config
        assertTrue(saved.autoProofread)
        assertTrue(saved.reviewTranscript)
    }

    @Test fun assistantPauseIsOptInScopedToLiveRecognitionAndDisabledByReview() {
        val live = defaultInputConfig(VoiceEngineMode.QWEN_REALTIME)
        assertEquals(0, live.pauseSendMs)
        assertEquals(0, live.copy(assistantSilenceMs = 42).normalized().assistantSilenceMs)
        assertEquals(0, live.copy(assistantSilenceMs = 2000, reviewTranscript = true).normalized().assistantSilenceMs)
        assertEquals(0, qwen.copy(assistantSilenceMs = 1500).normalized().assistantSilenceMs)
        val dir = temp.newFolder()
        val store = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }
        store.save(input, live.copy(assistantSilenceMs = 3000), "test")
        store.save(input, qwen, "other")
        val profiles = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }.state.value
        assertEquals(0, profiles.input.config.pauseSendMs)
        assertEquals(3000, profiles.inputProfiles[VoiceEngineMode.QWEN_REALTIME]?.config?.pauseSendMs)
    }

    @Test fun deepSeekPostsOnlyAudioAndKeepsSilencePreferencePerEngine() = runBlocking {
        val config = defaultInputConfig(VoiceEngineMode.DEEPSEEK).copy(stopOnSilence = true)
        val dir = temp.newFolder()
        val store = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }
        store.save(input, config, "test-only")
        store.save(input, qwen, "another")
        val reopened = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }.state.value
        assertFalse(reopened.input.config.stopOnSilence)
        assertEquals(config, reopened.inputProfiles[VoiceEngineMode.DEEPSEEK]?.config)
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("""{"text":" 你好 "}""").build())
            val auth = VoiceCredentials(config.copy(baseUrl = server.url("/v1").toString()), "test-only")
            assertEquals("你好", OpenAiVoiceClient().transcribe(auth, wav))
            val request = server.takeRequest()
            assertEquals("/v1/tools/asr", request.url.encodedPath)
            assertEquals("Bearer test-only", request.headers["Authorization"])
            val body = request.body!!.utf8()
            assertTrue(body.contains("name=\"file\""))
            assertFalse(body.contains("model") || body.contains("language") || body.contains("response_format"))
        }
    }
}
