package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.json.JSONObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenAiVoiceConfigTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmSecretCipher("voice-test") { key }

    @Test fun legacyRecordMigratesWithoutChangingEitherEngineOrPreferences() = runBlocking {
        val directory = temp.newFolder()
        val legacy = File(directory, "voice-preferences").apply { writeBytes(byteArrayOf(0, 150.toByte())) }
        val record = File(directory, "voice-openai.bin")
        val shared = JSONObject().put("version", 1).put("asrEngine", "OPENAI_COMPATIBLE")
            .put("ttsEngine", "OPENAI_COMPATIBLE").put("baseUrl", "https://example.org/v1///")
            .put("asrModel", "legacy-whisper").put("asrLanguage", "zh").put("ttsModel", "legacy-tts")
            .put("ttsVoice", "nova").put("noAuth", false).put("apiKey", "secret-voice-key")
        val original = cipher.encrypt(shared.toString().toByteArray())
        record.writeBytes(original)
        val store = OpenAiVoiceConfigStore(directory, cipher)
        store.refresh()
        assertArrayEquals(original, record.readBytes())
        assertEquals("legacy-whisper", store.state.value.input.config.asrModel)
        assertEquals("zh", store.state.value.input.config.asrLanguage)
        assertEquals("legacy-tts", store.state.value.reading.config.ttsModel)
        assertEquals("nova", store.state.value.reading.config.ttsVoice)
        VoiceService.entries.forEach { service ->
            assertTrue(store.state.value[service].hasKey)
            assertEquals(VoiceEngineMode.OPENAI_COMPATIBLE, store.state.value[service].config.engine(service))
            assertEquals("https://example.org/v1", store.state.value[service].config.baseUrl)
            assertEquals("secret-voice-key", store.credentials(service).token())
        }
        store.save(VoiceService.INPUT, store.state.value.input.config.copy(asrLanguage = "en"), "")
        val reopened = OpenAiVoiceConfigStore(directory, cipher)
        reopened.refresh()
        assertEquals("en", reopened.state.value.input.config.asrLanguage)
        assertFalse(reopened.state.value.input.hasKey)
        assertTrue(reopened.state.value.reading.hasKey)
        assertEquals("nova", reopened.state.value.reading.config.ttsVoice)
        assertEquals("secret-voice-key", reopened.credentials(VoiceService.READING).token())
        assertEquals(R.string.voice_key_required, assertThrows(VoiceFailure::class.java) {
            reopened.credentials(VoiceService.INPUT).token()
        }.resource)
        assertEquals(VoicePreference(false, 150), VoicePreferences.inDirectory(directory).data.first())
        assertArrayEquals(byteArrayOf(0, 150.toByte()), legacy.readBytes())
        assertFalse(record.readText().contains("secret-voice-key"))
        assertFalse(record.readText().contains("example.org"))
        assertEquals(2, directory.listFiles()!!.size)
    }

    @Test fun isolatedProfilesSendOnlyTheirOwnAuthenticationAndRejectStaleEditors() = runBlocking {
        MockWebServer().use { asr -> MockWebServer().use { tts ->
            asr.start()
            tts.start()
            val store = OpenAiVoiceConfigStore(temp.newFolder(), cipher)
            val input = OpenAiVoiceConfig(asrEngine = VoiceEngineMode.OPENAI_COMPATIBLE,
                baseUrl = asr.url("/recognition").toString(), asrModel = "local-asr")
            val reading = OpenAiVoiceConfig(ttsEngine = VoiceEngineMode.OPENAI_COMPATIBLE,
                baseUrl = tts.url("/reading").toString(), ttsVoice = "nova")
            store.save(VoiceService.INPUT, input, "asr-key", expectedRevision = 0)
            store.save(VoiceService.READING, reading, "reading-key", expectedRevision = 0)
            assertEquals(R.string.voice_settings_changed, assertThrows(VoiceFailure::class.java) {
                store.save(VoiceService.INPUT, input, "stale-key", expectedRevision = 0)
            }.resource)
            asr.enqueue(MockResponse.Builder().body("{\"text\":\"transcript\"}").build())
            tts.enqueue(MockResponse.Builder().body("audio").build())
            val client = OpenAiVoiceClient()
            assertEquals("transcript", client.transcribe(store.credentials(VoiceService.INPUT, 1), byteArrayOf(0, 1)))
            assertArrayEquals("audio".toByteArray(), client.speech(store.credentials(VoiceService.READING, 1), "reply", 1f))
            val dictationRequest = asr.takeRequest()
            val readingRequest = tts.takeRequest()
            assertEquals("/recognition/audio/transcriptions", dictationRequest.url.encodedPath)
            assertEquals("Bearer asr-key", dictationRequest.headers["Authorization"])
            assertEquals("/reading/audio/speech", readingRequest.url.encodedPath)
            assertEquals("Bearer reading-key", readingRequest.headers["Authorization"])
            store.save(VoiceService.READING, reading.copy(noAuth = true), expectedRevision = 1)
            assertEquals("asr-key", store.credentials(VoiceService.INPUT, 1).token())
            assertEquals("", store.credentials(VoiceService.READING, 2).token())
            assertEquals(R.string.voice_settings_changed, assertThrows(VoiceFailure::class.java) {
                store.credentials(VoiceService.READING, 1)
            }.resource)
        } }
    }

    @Test fun endpointChangeCannotSilentlyReuseCredentialsAndFailedWritesPreserveRecord() {
        val directory = temp.newFolder()
        val store = OpenAiVoiceConfigStore(directory, cipher)
        store.save(VoiceService.INPUT, OpenAiVoiceConfig(), "secret-key")
        val original = File(directory, "voice-openai.bin").readBytes()
        assertEquals(R.string.voice_endpoint_key_changed, assertThrows(VoiceFailure::class.java) {
            store.save(VoiceService.INPUT, OpenAiVoiceConfig(baseUrl = "https://other.example/v1"))
        }.resource)
        assertArrayEquals(original, File(directory, "voice-openai.bin").readBytes())
        store.save(VoiceService.INPUT, OpenAiVoiceConfig(baseUrl = "http://127.0.0.1:8000/v1", noAuth = true))
        assertEquals("", store.credentials(VoiceService.INPUT).token())
    }

    @Test fun corruptEncryptedRecordFailsClosedWithoutReplacingIt() {
        val directory = temp.newFolder()
        val bytes = byteArrayOf(1, 2, 3)
        val record = File(directory, "voice-openai.bin").apply { writeBytes(bytes) }
        val store = OpenAiVoiceConfigStore(directory, cipher)
        store.refresh()
        assertEquals(R.string.voice_config_failed, store.state.value.error)
        assertThrows(VoiceFailure::class.java) { store.credentials(VoiceService.INPUT) }
        assertThrows(VoiceFailure::class.java) { store.save(VoiceService.INPUT, OpenAiVoiceConfig(), "new-key") }
        assertArrayEquals(bytes, record.readBytes())
    }

    @Test fun rejectsInvalidUrlsAndAllowsHttpGateway() {
        listOf("ftp://example.org", "file:///tmp/audio", "not a URL", "https://", "https://user:pass@example.org",
            "https://example.org?token=secret", "https://example.org/#fragment", "https:example.org", "http://exa mple.org")
            .forEach { url -> assertThrows(url, VoiceFailure::class.java) { OpenAiVoiceConfig(baseUrl = url).normalized() } }
        assertEquals("http://127.0.0.1:8080/v1", OpenAiVoiceConfig(baseUrl = " http://127.0.0.1:8080/v1/// ").normalized().baseUrl)
        assertEquals(VoiceEngineMode.SYSTEM, OpenAiVoiceConfig().asrEngine)
        assertEquals(VoiceEngineMode.SYSTEM, OpenAiVoiceConfig().ttsEngine)
        assertThrows(VoiceFailure::class.java) { OpenAiVoiceConfig(asrModel = " ").normalized() }
    }
}
