package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenAiVoiceConfigTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmSecretCipher("voice-test") { key }

    @Test fun encryptedConfigRoundTripsWithoutChangingLegacyTwoBytes() = runBlocking {
        val directory = temp.newFolder()
        val legacy = File(directory, "voice-preferences").apply { writeBytes(byteArrayOf(0, 150.toByte())) }
        val config = OpenAiVoiceConfig(asrEngine = VoiceEngineMode.OPENAI_COMPATIBLE,
            ttsEngine = VoiceEngineMode.OPENAI_COMPATIBLE, baseUrl = "https://example.org/v1///", asrLanguage = "zh")
        val store = OpenAiVoiceConfigStore(directory, cipher)
        store.save(config, "secret-voice-key")
        assertEquals(VoicePreference(false, 150), VoicePreferences.inDirectory(directory).data.first())
        assertArrayEquals(byteArrayOf(0, 150.toByte()), legacy.readBytes())
        assertFalse(File(directory, "voice-openai.bin").readText().contains("secret-voice-key"))
        assertFalse(File(directory, "voice-openai.bin").readText().contains("example.org"))
        val reopened = OpenAiVoiceConfigStore(directory, cipher)
        reopened.refresh()
        assertEquals(config.copy(baseUrl = "https://example.org/v1"), reopened.state.value.config)
        assertTrue(reopened.state.value.hasKey)
        assertEquals("secret-voice-key", reopened.credentials().token())
        reopened.save(reopened.state.value.config.copy(ttsVoice = "nova"))
        assertEquals("secret-voice-key", reopened.credentials().token())
        reopened.save(reopened.state.value.config, "")
        assertFalse(reopened.state.value.hasKey)
        assertEquals(R.string.voice_key_required, assertThrows(VoiceFailure::class.java) { reopened.credentials().token() }.resource)
        reopened.save(reopened.state.value.config.copy(noAuth = true))
        assertEquals("", reopened.credentials().token())
        assertEquals(2, directory.listFiles()!!.size)
    }

    @Test fun endpointChangeCannotSilentlyReuseCredentialsAndFailedWritesPreserveRecord() {
        val directory = temp.newFolder()
        val store = OpenAiVoiceConfigStore(directory, cipher)
        store.save(OpenAiVoiceConfig(), "secret-key")
        val original = File(directory, "voice-openai.bin").readBytes()
        assertEquals(R.string.voice_endpoint_key_changed, assertThrows(VoiceFailure::class.java) {
            store.save(OpenAiVoiceConfig(baseUrl = "https://other.example/v1"))
        }.resource)
        assertArrayEquals(original, File(directory, "voice-openai.bin").readBytes())
        store.save(OpenAiVoiceConfig(baseUrl = "http://127.0.0.1:8000/v1", noAuth = true))
        assertEquals("", store.credentials().token())
    }

    @Test fun corruptEncryptedRecordFailsClosedWithoutReplacingIt() {
        val directory = temp.newFolder()
        val bytes = byteArrayOf(1, 2, 3)
        val record = File(directory, "voice-openai.bin").apply { writeBytes(bytes) }
        val store = OpenAiVoiceConfigStore(directory, cipher)
        store.refresh()
        assertEquals(R.string.voice_config_failed, store.state.value.error)
        assertThrows(VoiceFailure::class.java) { store.credentials() }
        assertThrows(VoiceFailure::class.java) { store.save(OpenAiVoiceConfig(), "new-key") }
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
