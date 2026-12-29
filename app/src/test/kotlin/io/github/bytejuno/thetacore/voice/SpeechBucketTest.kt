package io.github.bytejuno.thetacore.voice

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechBucketTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AesGcmSecretCipher("voice-oss-test") { key }
    private val file by lazy { File(temp.root, "test.enc") }
    private fun storage() = SpeechBucket(file, cipher)
    private val target = OssTarget("test-voice", "cn-beijing", "theta/pcm", false)
    private val keys = OssKeys("STS.Example000", "sample-secret", "dummy+/=~", "dummy-dash")
    private val id = "9fa49b47-f410-4b66-9411-f3319a1db123"
    private val sample = listOf(byteArrayOf(0, 8))
    private val task = """{"output":{"task_id":"trial_123"}}"""
    private val result = "http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/a.json?sig=signed%2Band"
    private fun done(url: String) = """{"output":{"task_status":"SUCCEEDED","result":{"transcription_url":"$url"}}}"""
    private val words = """{"transcripts":[{"text":"first"},{"text":"second"}]}"""

    // Cross-checked using Alibaba Cloud OSS Python SDK v2 1.4.2, SignerV4, fixed UTC and fake STS.
    @Test fun signaturesMatchSdkIncludingEscapedStsAndHost() {
        val record = OssRecord(OssInfo(target, "rev", 0), keys, emptyList())
        val obj = OssObject(record, id, Instant.parse("2026-01-02T03:04:05Z"))
        val prefix = "OSS4-HMAC-SHA256 Credential=STS.Example000/20260102/cn-beijing/oss/aliyun_v4_request,AdditionalHeaders=host,Signature="
        val put = obj.modify(RecordingBody(sample))
        assertEquals(prefix + "13c960cb820f7df7168c31151c8a0283c5e18eb45ce0fc72d3c34746492ece66", put.header("Authorization"))
        assertEquals(prefix + "fcad9ce03439f6a3703d10de630065ee654303a71f97935568dbeeceea6875bc", obj.modify(null).header("Authorization"))
        val link = obj.readLink().toHttpUrl()
        assertEquals("65d06478d33965032e29f1e87e96608c3d3522e574f8ce8a0ab760985674ca04", link.queryParameter("x-oss-signature"))
        assertEquals(keys.sts, link.queryParameter("x-oss-security-token"))
        assertEquals("900", link.queryParameter("x-oss-expires"))
        assertEquals(put.url.encodedPath, link.encodedPath)
    }

    @Test fun wavKeepsSilentMinutesAndUsesOneHeader() {
        val decoder = FileSamples(16_000, 1)
        decoder.feed(ByteBuffer.allocate(MAX_VOICE_PCM_BYTES))
        decoder.feed(ByteBuffer.wrap(sample.single()))
        val parts = decoder.finish()
        assertEquals(2, parts.size)
        assertEquals(1, parts.filter(::hasVoiceSamples).size)
        val body = RecordingBody(parts)
        val buffer = Buffer()
        body.writeTo(buffer)
        assertEquals(MAX_VOICE_PCM_BYTES + 46L, body.contentLength())
        assertEquals(body.contentLength(), buffer.size)
        assertEquals("RIFF", buffer.readUtf8(4))
        assertEquals(MAX_VOICE_PCM_BYTES + 38, buffer.readIntLe())
        buffer.skip(32)
        assertEquals(MAX_VOICE_PCM_BYTES + 2, buffer.readIntLe())
        buffer.skip(MAX_VOICE_PCM_BYTES.toLong())
        assertArrayEquals(sample.single(), buffer.readByteArray())
        assertThrows(IllegalArgumentException::class.java) { RecordingBody(listOf(ByteArray(3))) }
        assertThrows(IllegalArgumentException::class.java) { RecordingBody(List(16) { sample.single() }) }
    }

    @Test fun validatesDestinationAndCredentialsBeforePersisting() {
        listOf(target.copy(bucket = "other.com"), target.copy(bucket = "-abc"), target.copy(region = "bad@host"),
            target.copy(prefix = "abc/../x"), target.copy(prefix = "x%2Fy"), target.copy(prefix = "a//b")).forEach {
            assertThrows(IllegalArgumentException::class.java) { it.validate() }
        }
        assertThrows(IllegalArgumentException::class.java) { OssKeys(keys.id, keys.secret, "", keys.dash).validate() }
        assertThrows(IllegalArgumentException::class.java) { OssKeys(keys.id, keys.secret, keys.sts, "invalid\nkey").validate() }
        assertFalse(file.exists())
    }

    @Test fun encryptedRecordRejectsStaleConfirmationAndDestinationChangesWithoutKeys() = runBlocking {
        val store = storage()
        val saved = store.save(null, target, keys)
        assertEquals(saved, storage().info())
        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        for (secret in listOf(keys.id, keys.dash, keys.sts, keys.secret, target.bucket)) {
            assertFalse(raw.contains(secret))
            assertFalse(saved.toString().contains(secret) && secret != target.bucket)
        }
        assertTrue(runCatching { store.save(saved, target.copy(international = true), null) }.isFailure)
        val updated = store.save(saved, target, null)
        assertNotEquals(saved.revision, updated.revision)
        val denied = runCatching { store.transcribe(saved, sample, OssFileApi({ fail("stale upload"); "" })) }
        assertEquals(R.string.voice_settings_changed, (denied.exceptionOrNull() as VoiceFailure).resource)
        assertTrue(runCatching { store.clear(saved) }.isFailure)
        store.clear(updated)
        assertNull(store.info())
    }

    @Test fun submitsOncePollsAndFetchesOnlyOverHttpsWithoutAuthorization() = runBlocking {
        val store = storage()
        val saved = store.save(null, target.copy(international = true), keys)
        val log = mutableListOf<Request>()
        val api = OssFileApi({ request ->
            log.add(request)
            assertTrue(request.url.isHttps)
            when (log.size) {
                1 -> {
                    assertEquals(target.host, request.url.host)
                    assertEquals("private", request.header("x-oss-object-acl"))
                    assertEquals(1, storage().info()?.pending)
                    ""
                }
                2 -> {
                    assertEquals("enable", request.header("X-DashScope-Async"))
                    val payload = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
                    assertFalse(payload.contains(keys.secret))
                    assertFalse(payload.contains(keys.dash))
                    val json = JSONObject(payload)
                    assertEquals("qwen3-asr-flash-filetrans", json.getString("model"))
                    val url = json.getJSONObject("input").getString("file_url").toHttpUrl()
                    assertEquals(log.first().url.encodedPath, url.encodedPath)
                    assertEquals(target.host, url.host)
                    task
                }
                3 -> """{"output":{"task_status":"RUNNING"}}"""
                4 -> done(result)
                5 -> {
                    assertNull(request.header("Authorization"))
                    assertNull(request.header("x-oss-security-token"))
                    assertEquals(result.replace("http:", "https:"), request.url.toString())
                    words
                }
                6 -> { assertEquals(log.first().url, request.url); "" }
                else -> error("unexpected request")
            }
        }, {})
        assertEquals("first\nsecond", store.transcribe(saved, sample, api))
        assertEquals(listOf("PUT","POST","GET","GET","GET","DELETE"), log.map { it.method })
        log.subList(1, 4).forEach {
            assertEquals("dashscope-intl.aliyuncs.com", it.url.host)
            assertEquals("Bearer " + keys.dash, it.header("Authorization"))
            assertNull(it.header("x-oss-security-token"))
        }
        assertEquals(saved, store.info())
    }

    @Test fun refusesUnexpectedResultLocationsAndDeletesRecording() = runBlocking {
        val store = storage()
        val saved = store.save(null, target, keys)
        for (url in listOf("https://localhost/test", result.replace(".com/", ".com.example.com/"),
            result.replace("http://", "https://user@"), result.replace(".com/", ".com:1234/"))) {
            val seen = mutableListOf<String>()
            val api = OssFileApi({ request ->
                seen.add(request.method)
                when (request.method) { "POST" -> task; "GET" -> done(url); else -> "" }
            }, {})
            assertTrue(runCatching { store.transcribe(saved, sample, api) }.isFailure)
            assertEquals(listOf("PUT", "POST", "GET", "DELETE"), seen)
            assertEquals(0, store.info()?.pending)
        }
    }

    @Test fun cancellationDuringPollingDeletesTheExactObject() = runBlocking {
        val store = storage()
        val saved = store.save(null, target, keys)
        val started = CompletableDeferred<Unit>()
        val requests = mutableListOf<Request>()
        val api = OssFileApi({ request ->
            requests.add(request)
            if (request.method == "POST") task else ""
        }, { started.complete(Unit); awaitCancellation() })
        val job = launch { store.transcribe(saved, sample, api) }
        withTimeout(5000) { started.await() }
        job.cancelAndJoin()
        assertEquals(listOf("PUT", "POST", "DELETE"), requests.map { it.method })
        assertEquals(requests.first().url, requests.last().url)
        assertEquals(0, store.info()?.pending)
    }

    @Test fun pollingIsBoundedAndNeverSubmitsTwice() = runBlocking {
        val store = storage()
        val saved = store.save(null, target, keys)
        val methods = mutableListOf<String>()
        val api = OssFileApi({ request ->
            methods.add(request.method)
            when (request.method) { "POST" -> task; "GET" -> """{"output":{"task_status":"PENDING"}}"""; else -> "" }
        }, {})
        val outcome = runCatching { store.transcribe(saved, sample, api) }
        assertEquals(R.string.oss_timeout, (outcome.exceptionOrNull() as VoiceFailure).resource)
        assertEquals(1, methods.count { it == "POST" })
        assertEquals(360, methods.count { it == "GET" })
        assertEquals("DELETE", methods.last())
        assertEquals(0, store.info()?.pending)
    }

    @Test fun unconfirmedPutRemainsJournaledEvenIfFirstDeleteSucceeds() = runBlocking {
        val store = storage()
        val saved = store.save(null, target, keys)
        val methods = mutableListOf<String>()
        val api = OssFileApi({ request ->
            methods.add(request.method)
            if (request.method == "PUT") throw IOException("timeout")
            ""
        })
        assertTrue(runCatching { store.transcribe(saved, sample, api) }.isFailure)
        assertEquals(1, storage().info()?.pending)
        assertEquals(0, storage().retry(api))
        assertEquals(listOf("PUT", "DELETE", "DELETE"), methods)
    }

    @Test fun failedCleanupSurvivesRestartAndAllowsSameTargetStsRotation() = runBlocking {
        val store = storage()
        val saved = store.save(null, target, keys)
        val seen = mutableListOf<Request>()
        val api = OssFileApi({ request ->
            seen.add(request)
            when {
                request.method == "DELETE" -> throw IOException("expired")
                request.method == "POST" -> task
                request.url.host == target.host -> ""
                request.url.host.startsWith("dashscope-result") -> words
                else -> done(result)
            }
        }, {})
        assertEquals("first\nsecond", store.transcribe(saved, sample, api))
        val fresh = storage()
        val pending = fresh.info()!!
        assertEquals(1, pending.pending)
        assertTrue(runCatching { fresh.clear(pending) }.isFailure)
        assertTrue(runCatching { fresh.save(pending, target.copy(bucket = "different"), keys) }.isFailure)
        assertTrue(runCatching { fresh.transcribe(pending, sample, api) }.isFailure)
        assertEquals(1, seen.count { it.method == "PUT" })
        val updated = fresh.save(pending, target, OssKeys(keys.id, keys.secret, "updated", keys.dash))
        assertEquals(1, updated.pending)
        assertEquals(0, fresh.retry(OssFileApi({ req ->
            assertEquals("DELETE", req.method)
            assertEquals(seen.first().url, req.url)
            assertEquals("updated", req.header("x-oss-security-token"))
            ""
        })))
        assertEquals(0, storage().info()?.pending)
    }
}
