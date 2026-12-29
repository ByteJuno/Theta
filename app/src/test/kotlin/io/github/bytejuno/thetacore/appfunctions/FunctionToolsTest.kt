package io.github.bytejuno.thetacore.appfunctions

import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.chat.toolTimelineArgPreview
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class FunctionToolsTest {
    private val env = ToolEnv("run", "A", "call", false, { _, _ -> })
    private val background = ToolEnv("run", "A", "call", true, { _, _ -> })
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
    private val valid = json("""{"package":"example.notes","function_id":"Notes#create","parameters":{"body":"private"}}""")
    private var requests = 0
    private var discoveryQuery = FunctionQuery.parse("")
    private var before: () -> Unit = {}
    private var after: suspend () -> Unit = {}
    private val gateway = object : FunctionGateway {
        override suspend fun discover(target: String?, id: String?, query: FunctionQuery): JsonObject {
            discoveryQuery = query
            requests++
            return buildJsonObject { put("target", target); put("id", id) }
        }
        override suspend fun execute(target: String, id: String, parameters: JsonObject, onSubmit: () -> Unit): JsonObject {
            before()
            onSubmit()
            requests++
            after()
            return buildJsonObject { put("package", target); put("function_id", id); put("parameters", parameters) }
        }
    }
    private val read = functionTools(gateway).first()
    private val write = functionTools(gateway).last()

    @Test fun scopeAndDiscoveryFilters() = runBlocking {
        assertEquals(ToolRisk.READ, read.spec.risk)
        assertTrue(read.spec.idempotent)
        assertEquals(ToolRisk.DEVICE_CONTROL, write.spec.risk)
        assertFalse(write.spec.idempotent)
        val filtered = read.call(JsonObject(valid - "parameters"), env)
        assertEquals(ToolEffect.NONE, filtered.effect)
        assertEquals(json("""{"target":"example.notes","id":"Notes#create"}"""), filtered.structured)
        assertFalse(read.call(json("{}"), env).isError)
        assertTrue(read.call(valid, env).isError)
        assertTrue(read.call(json("""{"function_id":"bad"}"""), env).isError)
        assertEquals(2, requests)
    }

    @Test fun keywordSearchIsReadOnlyAndCannotMixWithExactId() = runBlocking {
        val result = read.call(json("""{"package":"example.notes","query":"  cal 创建 CAL "}"""), env)
        assertFalse(result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
        assertTrue(discoveryQuery.matches("Calendar", "创建活动"))
        assertFalse(discoveryQuery.matches("Calendar"))
        assertTrue(read.call(json("""{"package":"example.notes","function_id":"create","query":"foo"}"""), env).isError)
        assertTrue(read.call(json("""{"query":4}"""), env).isError)
        assertTrue(read.call(json("""{"query":"a\u202eb"}"""), env).isError)
        assertTrue(read.call(buildJsonObject { put("query", "x".repeat(201)) }, env).isError)
        assertTrue(write.call(JsonObject(valid + ("query" to JsonPrimitive("create"))), env).isError)
        assertEquals(1, requests)
    }

    @Test fun filterRunsBeforePageLimitAndReportsIncompleteScans() {
        val rows = (1..4200).toList()
        val needle = functionCatalogPage(rows.take(400)) { it == 400 }
        assertEquals(listOf(400), needle.entries)
        assertFalse(needle.truncated)
        val first = functionCatalogPage(rows) { it > 100 }
        assertEquals((101..164).toList(), first.entries)
        assertTrue(first.truncated)
        var inspected = 0
        val beyondScan = functionCatalogPage(rows) { inspected++; it == 4199 }
        assertTrue(beyondScan.entries.isEmpty())
        assertTrue(beyondScan.truncated)
        assertEquals(4096, inspected)
        assertFalse(functionCatalogPage((1..64).toList()) { true }.truncated)
    }

    @Test fun noBackgroundAccess() = runBlocking {
        assertTrue(read.call(json("{}"), background).isError)
        assertTrue(write.call(valid, background).isError)
        assertEquals(0, requests)
    }

    @Test fun dispatchesReviewedArgumentsOnceAndHidesValuesFromTimeline() = runBlocking {
        val response = write.call(valid, env)
        assertEquals(valid, response.structured)
        assertEquals(ToolEffect.APPLIED, response.effect)
        assertEquals(1, requests)
        assertEquals("example.notes · Notes#create", toolTimelineArgPreview(APP_FUNCTION_EXECUTE, valid.toString()))
    }

    @Test fun rejectsInvalidOrUnreviewedData() = runBlocking {
        for (patch in listOf("""{"package":"bad name"}""", """{"package":5}""", """{"function_id":" "}""",
            """{"function_id":"a\u202eb"}""", """{"extra":1}""", """{"parameters":null}""",
            """{"parameters":{"a":[1,"2"]}}""", """{"parameters":{"a":[]}}""",
            """{"parameters":{"bad.key":true}}""", """{"parameters":{"a":9223372036854775808}}""",
            """{"parameters":{"a":1e999}}""", """{"parameters":{"a":[{},3]}}""")) {
            val result = write.call(JsonObject(valid + json(patch)), env)
            assertTrue(patch, result.isError)
            assertEquals(ToolEffect.NONE, result.effect)
        }
        for (key in valid.keys) assertTrue(write.call(JsonObject(valid - key), env).isError)
        assertEquals(0, requests)
    }

    @Test fun enforcesPayloadBounds() {
        val doc = buildJsonObject { put("x", "x".repeat(8192)) }
        val array = buildJsonObject { put("a", JsonArray(List(65) { JsonPrimitive(1) })) }
        var deep = json("{}")
        repeat(7) { deep = buildJsonObject { put("more", deep) } }
        for (value in listOf(doc, array, deep)) assertThrows(IllegalArgumentException::class.java) { validateParameters(value) }
    }

    @Test fun noEffectOnPermissionDenialOrDisabledFunction() = runBlocking {
        for (ex in listOf(SecurityException(), FunctionAccessDisabled(), UnsupportedOperationException())) {
            before = { throw ex }
            val result = write.call(valid, env)
            assertTrue(result.isError)
            assertEquals(ToolEffect.NONE, result.effect)
        }
        assertEquals(0, requests)
    }

    @Test fun submittedFailureDoesNotExposeDetailsOrRetry() = runBlocking {
        after = { error("private failure") }
        val result = write.call(valid, env)
        assertTrue(result.isError)
        assertFalse(result.text.contains("private"))
        assertEquals(ToolEffect.UNKNOWN, result.effect)
        assertEquals(1, requests)
    }

    @Test fun timeoutCancelsPendingRequestAndReportsUncertainEffect() = runBlocking {
        var cancelled = false
        after = { try { awaitCancellation() } finally { cancelled = true } }
        val result = functionTools(gateway, 100).last().call(valid, env)
        assertTrue(cancelled)
        assertEquals(ToolEffect.UNKNOWN, result.effect)
        assertEquals(1, requests)
    }

    @Test fun parentCancellationPropagates() = runBlocking {
        after = { throw CancellationException("stop") }
        try {
            write.call(valid, env)
            fail()
        } catch (_: CancellationException) { assertEquals(1, requests) }
    }
}
