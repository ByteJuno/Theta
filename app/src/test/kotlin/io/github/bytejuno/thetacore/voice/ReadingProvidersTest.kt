package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

class ReadingProvidersTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmSecretCipher("reading-test") { key }
    private val mini = defaultReadingConfig(VoiceEngineMode.MINIMAX)
    private val google = defaultReadingConfig(VoiceEngineMode.GEMINI)
    private val reading = VoiceService.READING

    @Test fun encryptedProfilesSurviveSwitchesWithIndependentKeysAndPreviewNeverPersists() {
        val dir = temp.newFolder()
        val store = OpenAiVoiceConfigStore(dir, cipher)
        store.save(reading, mini, "mini-secret")
        val file = File(dir, "voice-openai.bin")
        val bytes = file.readBytes()
        assertEquals("draft", store.preview(google, "draft", 1).token())
        assertEquals(R.string.voice_key_required, assertThrows(VoiceFailure::class.java) {
            store.preview(google.copy(baseUrl = mini.baseUrl), null, 1).token()
        }.resource)
        assertArrayEquals(bytes, file.readBytes())
        store.save(reading, google.copy(style = "calm"), "google-secret", 1)
        assertEquals(R.string.voice_settings_changed, assertThrows(VoiceFailure::class.java) {
            store.preview(mini, null, 1)
        }.resource)
        store.save(reading, OpenAiVoiceConfig())
        val reopened = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }
        assertFalse(reopened.state.value.reading.hasKey)
        assertEquals("calm", reopened.state.value.readingProfiles[google.ttsEngine]!!.config.style)
        assertEquals("mini-secret", reopened.preview(mini, null, 0).token())
        assertEquals(R.string.voice_endpoint_key_changed, assertThrows(VoiceFailure::class.java) {
            reopened.preview(mini.copy(baseUrl = google.baseUrl), null, 0)
        }.resource)
        reopened.save(reading, mini, "")
        assertEquals("google-secret", reopened.preview(google, null, 1).token())
        assertFalse(reopened.state.value.toString().contains("secret"))
        assertFalse(file.readText().contains("secret"))
    }

    @Test fun v2WhileOnSystemArchivesOldOpenAiProfileOnly() {
        val dir = temp.newFolder()
        val json = """{"version":2,"input":{"engine":"SYSTEM","apiKey":"","baseUrl":"https://example.org","noAuth":false,"asrLanguage":"en","asrModel":"old"},
            "reading":{"engine":"SYSTEM","apiKey":"old-key","baseUrl":"https://tts.example.org","noAuth":false,"ttsModel":"old","ttsVoice":"echo"}}"""
        File(dir, "voice-openai.bin").writeBytes(cipher.encrypt(json.toByteArray()))
        val store = OpenAiVoiceConfigStore(dir, cipher).apply { refresh() }
        assertEquals(VoiceEngineMode.SYSTEM, store.state.value.reading.config.ttsEngine)
        val archived = store.state.value.readingProfiles.getValue(VoiceEngineMode.OPENAI_COMPATIBLE)
        assertEquals("echo", archived.config.ttsVoice)
        store.save(reading, mini, "new-key")
        assertEquals("old-key", store.preview(archived.config, null, 1).token())
        assertEquals("en", store.state.value.input.config.asrLanguage)
    }

    private fun MockWebServer.respond(json: String) = enqueue(MockResponse.Builder().body(json).build())
    private fun MockWebServer.auth(config: OpenAiVoiceConfig) = VoiceCredentials(config.copy(baseUrl = url("/v1").toString()), "test-token")

    @Test fun miniMaxParsesHexAndAccountVoicesAndHandlesBodyErrors() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = OpenAiVoiceClient()
            val auth = server.auth(mini)
            server.respond("""{"data":{"audio":"4944ff00"},"base_resp":{"status_code":0}}""")
            assertArrayEquals(byteArrayOf(73,68,-1,0), client.speech(auth, "你好", 3f))
            val request = server.takeRequest()
            assertEquals("/v1/t2a_v2", request.url.encodedPath)
            assertEquals("Bearer test-token", request.headers["Authorization"])
            val body = JSONObject(request.body!!.utf8())
            assertEquals("你好", body.getString("text"))
            assertEquals(2.0, body.getJSONObject("voice_setting").getDouble("speed"), 0.0)
            assertEquals(mini.ttsVoice, body.getJSONObject("voice_setting").getString("voice_id"))
            server.respond("""{"base_resp":{"status_code":0},"voice_generation":[{"voice_id":"my-id","voice_name":"小白","description":["中文","轻柔"]}],
                "system_voice":[{"voice_id":"my-id"},{"voice_id":"bad\nid"},{"voice_id":"news"}]}""")
            val voices = client.voices(auth)
            assertEquals(listOf("my-id", "news"), voices.map { it.id })
            assertEquals("my-id", filterVoices(voices, "轻柔 白 ID").single().id)
            assertEquals("/v1/get_voice", server.takeRequest().url.encodedPath)
            for ((code, hex) in listOf(1004 to "00", 2013 to "00", 0 to "a", 0 to "zz")) {
                server.respond("""{"base_resp":{"status_code":$code,"status_msg":"sensitive"},"data":{"audio":"$hex"}}""")
                val failure = runCatching { client.speech(auth, "test", 1f) }.exceptionOrNull() as VoiceFailure
                assertEquals(if (code == 1004) R.string.voice_auth_failed else R.string.voice_remote_failed, failure.resource)
                assertFalse(failure.toString().contains("sensitive"))
            }
        }
    }

    @Test fun googleInteractionsAndOlderGenerateContentSelectDifferentParsersAndKeepKeyOutOfUrl() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = OpenAiVoiceClient()
            val auth = server.auth(google.copy(style = "soft"))
            val wav = monoPcmWav(byteArrayOf(1,2), 24000)
            val data = Base64.getEncoder().encodeToString(wav)
            server.respond("""{"steps":[{"type":"model_output","content":[{"type":"text"},{"type":"audio","data":"$data"}]}]}""")
            assertArrayEquals(wav, client.speech(auth, "hello", 1.2f))
            val req = server.takeRequest()
            assertEquals("/v1/interactions", req.url.encodedPath)
            assertNull(req.url.query)
            assertEquals("test-token", req.headers["x-goog-api-key"])
            assertNull(req.headers["Authorization"])
            val body = JSONObject(req.body!!.utf8())
            assertFalse(body.getBoolean("store"))
            assertEquals("Kore", body.getJSONObject("generation_config").getJSONArray("speech_config").getJSONObject(0).getString("voice"))
            val part = body.getJSONArray("input").getJSONObject(0).getJSONArray("content").getJSONObject(0)
            assertEquals("soft", part.getJSONArray("annotations").getJSONObject(0).getString("style"))
            server.respond("""{"voices":[{"id":"Puck","display_name":"Puck","language_code":"en","gender":"male"}]}""")
            assertEquals("Puck", filterVoices(client.voices(auth), "en male").single().id)
            val list = server.takeRequest()
            assertEquals("GET", list.method)
            assertEquals("prebuilt", list.url.queryParameter("type"))
            assertEquals("test-token", list.headers["x-goog-api-key"])
            val old = server.auth(google.copy(ttsModel = "gemini-2.5-flash-preview-tts"))
            server.respond("""{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;codec=pcm;rate=24000","data":"AQI="}}]}}]}""")
            val wrapped = client.speech(old, "text", 1f)
            assertEquals(24000, ByteBuffer.wrap(wrapped).order(ByteOrder.LITTLE_ENDIAN).getInt(24))
            assertArrayEquals(wav, wrapped)
            assertEquals("/v1/models/gemini-2.5-flash-preview-tts:generateContent", server.takeRequest().url.encodedPath)
            server.respond("""{"steps":[{"type":"model_output","content":[{"type":"audio","data":"AQI="}]}]}""")
            assertTrue(runCatching { client.speech(auth, "test", 1f) }.exceptionOrNull() is VoiceFailure)
        }
    }

    @Test fun redirectsAreNeverFollowedAndUnsupportedStylesAreOmitted() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(307).addHeader("Location", server.url("/other").toString()).build())
            server.respond("not audio")
            assertTrue(runCatching { OpenAiVoiceClient().speech(server.auth(google), "test", 1f) }.exceptionOrNull() is VoiceFailure)
            assertEquals(1, server.requestCount)
            val old = defaultReadingConfig(VoiceEngineMode.OPENAI_COMPATIBLE).copy(style = "calm")
            assertFalse(old.speechBody("test", 1f).has("instructions"))
            assertEquals("calm", old.copy(ttsModel = "gpt-4o-mini-tts").speechBody("test", 1f).getString("instructions"))
        }
    }

    @Test fun offlineChoicesAndLongRepliesStayWithinLimits() {
        assertEquals(30, builtInVoices(google).distinctBy { it.id }.size)
        assertEquals(1, filterVoices(builtInVoices(mini), "mandarin anchor").size)
        val text = "字".repeat(379) + "。" + "😀".repeat(3000)
        val chunks = speechChunks(text, google.ttsEngine).toList()
        assertTrue(chunks.all { it.length <= 650 && !it.last().isHighSurrogate() })
        assertEquals(380, chunks.first().length)
        assertEquals(text, chunks.joinToString(""))
    }
}
