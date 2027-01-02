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
                "voice_cloning":[{"voice_id":"clone-1","voice_name":"我授权的复刻"}],
                "system_voice":[{"voice_id":"my-id"},{"voice_id":"bad\nid"},{"voice_id":"news"}]}""")
            val catalog = client.voices(auth)
            assertEquals(listOf("clone-1", "my-id", "news"), catalog.voices.map { it.id })
            assertEquals(ReadingVoiceGroup.REPLICATED, catalog.voices.first().group)
            assertEquals(ReadingVoiceGroup.DESIGNED, catalog.voices[1].group)
            assertEquals(ReadingVoiceGroup.SERVICE_PRESET, catalog.voices.last().group)
            assertEquals("clone-1", filterVoices(catalog.voices, "授权 复刻").single().id)
            assertFalse(catalog.partial)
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
            val first = client.voices(auth)
            assertEquals("Puck", filterVoices(first.voices, "en male").single().id)
            assertFalse(first.partial)
            val list = server.takeRequest()
            assertEquals("GET", list.method)
            assertNull(list.url.queryParameter("type"))
            assertEquals("100", list.url.queryParameter("page_size"))
            assertNull(list.url.queryParameter("page_token"))
            assertEquals("test-token", list.headers["x-goog-api-key"])
            server.respond("""{"voices":[{"id":"voice_designed","display_name":"深夜讲述","type":"prompted","language_code":"zh-CN","description":"温柔低沉"}],"next_page_token":"next-a"}""")
            server.respond("""{"voices":[{"id":"voice_cloned","display_name":"我的复刻","type":"replicated","accent":"上海"}]}""")
            val all = client.voices(auth)
            assertEquals(listOf("voice_designed", "voice_cloned"), all.voices.map { it.id })
            assertEquals(listOf(ReadingVoiceGroup.DESIGNED, ReadingVoiceGroup.REPLICATED), all.voices.map { it.group })
            assertEquals(ReadingVoiceGroup.DESIGNED, filterVoices(all.voices, "zh-CN 低沉").single().group)
            val pageOne = server.takeRequest()
            val pageTwo = server.takeRequest()
            assertEquals("100", pageOne.url.queryParameter("page_size"))
            assertNull(pageOne.url.queryParameter("type"))
            assertNull(pageOne.url.queryParameter("page_token"))
            assertEquals("next-a", pageTwo.url.queryParameter("page_token"))
            assertNull(pageTwo.url.queryParameter("type"))
            server.respond("""{"voices":[{"id":"Puck","display_name":"Puck","type":"prebuilt"},{"id":"voice_x","display_name":"custom","type":"prompted"}]}""")
            val legacy = client.voices(server.auth(google.copy(ttsModel = "gemini-2.5-flash-preview-tts")))
            assertEquals(listOf("Puck"), legacy.voices.map { it.id })
            assertEquals(ReadingVoiceGroup.SERVICE_PRESET, legacy.voices.single().group)
            val legacyRequest = server.takeRequest()
            assertEquals("/v1/voices", legacyRequest.url.encodedPath)
            assertEquals("prebuilt", legacyRequest.url.queryParameter("type"))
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

    @Test fun malformedGeminiCatalogPagesStopAndKnownServiceErrorsStayGeneric() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = OpenAiVoiceClient()
            val auth = server.auth(google)
            server.respond("""{"voices":[{"id":"Puck","display_name":"Puck"}],"next_page_token":"same"}""")
            server.respond("""{"voices":[{"id":"Puck","display_name":"Duplicate"},{"id":"Kore","display_name":"Kore"}],"next_page_token":"same"}""")
            val repeated = client.voices(auth)
            assertEquals(listOf("Puck", "Kore"), repeated.voices.map { it.id })
            assertTrue(repeated.partial)
            server.takeRequest()
            server.takeRequest()
            server.respond("""{"error":{"code":403,"message":"private key or account details"}}""")
            val failure = runCatching { client.voices(auth) }.exceptionOrNull() as VoiceFailure
            assertEquals(R.string.voice_remote_failed, failure.resource)
            assertFalse(failure.toString().contains("private key"))
            server.takeRequest()
            val malformed = runCatching {
                decodeGeminiCatalogPage(
                    """{"voices":[],"next_page_token":"bad\npage"}""".toByteArray(),
                    prebuiltOnly = false,
                )
            }
            assertTrue(malformed.isFailure)
        }
    }

    @Test fun geminiCatalogStopsAtOneThousandVoicesAndMarksTheRemainingPages() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(10) { page ->
                val items = org.json.JSONArray()
                repeat(120) { index ->
                    val number = page * 120 + index
                    items.put(JSONObject().put("id", "voice-$number").put("display_name", "Voice $number"))
                }
                val json = JSONObject().put("voices", items).apply {
                    if (page != 9) put("next_page_token", "page-${page + 1}")
                }
                server.respond(json.toString())
            }
            val catalog = OpenAiVoiceClient().voices(server.auth(google))
            assertEquals(MAX_READING_CATALOG_VOICES, catalog.voices.size)
            assertEquals(MAX_READING_CATALOG_VOICES, catalog.voices.map { it.id }.distinct().size)
            assertTrue(catalog.partial)
            assertEquals(9, server.requestCount)
        }
    }

    @Test fun camelCaseCatalogMetadataAndOpaqueCursorKeepExistingEndpointAndLegacyScope() = runBlocking {
        val page = """{"voices":[
            {"voiceId":"voice_a","voiceType":"REPLICATED","languageCode":"zh-CN","displayName":"清晨"},
            {"voice_id":"voice_b","voice_type":"PROMPTED"},
            {"name":"voices/voice_custom"},
            {"name":"voices/Kore","type":"PREBUILT"}],"nextPageToken":"x+/=?&a=b"}"""
        assertEquals(listOf("Kore"), decodeGeminiCatalogPage(page.toByteArray(), true).voices.map { it.id })
        MockWebServer().use { server ->
            server.start()
            server.respond(page)
            server.respond("""{"voices":[]}""")
            val result = OpenAiVoiceClient().voices(server.auth(google))
            assertFalse(result.partial)
            assertEquals(listOf("voice_a", "voice_b", "voice_custom", "Kore"), result.voices.map { it.id })
            assertEquals("voice_a", filterVoices(result.voices, "清晨 zh-cn").single().id)
            assertEquals(listOf(ReadingVoiceGroup.REPLICATED, ReadingVoiceGroup.DESIGNED,
                ReadingVoiceGroup.DESIGNED, ReadingVoiceGroup.SERVICE_PRESET), result.voices.map { it.group })
            val first = server.takeRequest()
            val second = server.takeRequest()
            assertEquals(first.url.encodedPath, second.url.encodedPath)
            assertEquals("x+/=?&a=b", second.url.queryParameter("page_token"))
            assertEquals(setOf("page_size", "page_token"), second.url.queryParameterNames)
            assertEquals("test-token", second.headers["x-goog-api-key"])
        }
    }

    @Test fun geminiCatalogCapsPaginationEvenWhenPagesAreEmpty() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            repeat(10) { index -> server.respond("""{"voices":[],"nextPageToken":"page-$index"}""") }
            val result = OpenAiVoiceClient().voices(server.auth(google))
            assertTrue(result.partial)
            assertTrue(result.voices.isEmpty())
            assertEquals(10, server.requestCount)
        }
    }

    @Test fun geminiCatalogCombinesBuiltInAndAccountVoicesWithoutShowingDuplicateIds() {
        val remote = listOf(
            ReadingVoice("Puck", "Puck from service", group = ReadingVoiceGroup.SERVICE_PRESET),
            ReadingVoice("voice_design", "Custom design", group = ReadingVoiceGroup.DESIGNED),
        )
        val merged = voiceGroups(remote, builtInVoices(google)).values.flatten()
        assertEquals(ReadingVoiceGroup.SERVICE_PRESET, merged.first().group)
        assertEquals("Puck from service", merged.first().name)
        assertEquals(1, merged.count { it.id == "Puck" })
        assertTrue(builtInVoices(google).all { it.group == ReadingVoiceGroup.BUILT_IN })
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
