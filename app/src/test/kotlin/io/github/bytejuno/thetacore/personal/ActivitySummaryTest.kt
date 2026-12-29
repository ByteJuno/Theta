package io.github.bytejuno.thetacore.personal

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ActivitySummaryTest {
    private var open = true
    private var reads = 0
    private var reader: (ActivityQuery, Long, Long) -> JsonObject = { _, _, _ -> buildJsonObject { put("available", false) } }
    private val tool = ActivitySummary(object : ActivityStore {
        override fun allowed(kind: ActivityKind) = open
        override suspend fun read(query: ActivityQuery, start: Long, end: Long): JsonObject {
            reads++
            return reader(query, start, end)
        }
    }) { 3000000000L }
    private fun ask(raw: String, unattended: Boolean = false) = runBlocking {
        tool.call(Json.parseToJsonElement(raw).jsonObject, ToolEnv("r", "s", "c", unattended, { _, _ -> }))
    }

    @Test fun refusesUnattendedDeniedAndInvalidScopes() {
        assertTrue(ask("""{"kind":"location"}""", true).isError)
        listOf("{}", """{"kind":"location","hours":25}""", """{"kind":"steps","limit":2}""",
            """{"kind":"sleep","hours":721}""", """{"kind":"app_usage","hours":169}""",
            """{"kind":"recent_apps","limit":31}""", """{"kind":"oxygen","hours":"1"}""",
            """{"kind":"location","precision":"exact"}""").forEach { assertTrue(it, ask(it).isError) }
        open = false
        assertTrue(ask("""{"kind":"steps"}""").isError)
        assertEquals(0, reads)
    }

    @Test fun revocationAndServiceFailuresDoNotLeakData() {
        reader = { _, _, _ -> open = false; buildJsonObject { put("private", 19) } }
        val response = ask("""{"kind":"steps"}""")
        assertTrue(response.isError)
        assertNull(response.structured)
        assertFalse(response.toString().contains("private"))
        open = true
        reader = { _, _, _ -> throw SecurityException("private") }
        assertFalse(ask("""{"kind":"sleep"}""").toString().contains("private"))
    }

    @Test fun environmentIsCurrentOnlyAndRequiresAttendanceAndAccess() {
        val raw = """{"kind":"environment"}"""
        assertTrue(ask(raw, true).isError)
        assertTrue(ask("""{"kind":"environment","hours":1}""").isError)
        assertTrue(ask("""{"kind":"environment","limit":1}""").isError)
        open = false
        assertTrue(ask(raw).isError)
        assertEquals(0, reads)
        open = true
        reader = { q, start, end ->
            assertEquals(ActivityKind.ENVIRONMENT, q.kind)
            assertEquals(start, end)
            buildJsonObject { put("available", true) }
        }
        val doc = requireNotNull(ask(raw).structured).jsonObject
        assertEquals(JsonPrimitive(3000000000L), doc["queried_at_ms"])
        assertFalse("start_ms" in doc || "end_ms" in doc)
    }

    @Test fun approvedWindowUsesLongArithmeticAndPreservesMissingData() {
        reader = { query, start, end ->
            assertEquals(ActivityKind.HEART, query.kind)
            assertEquals(2592000000L, end - start)
            buildJsonObject { put("available", false) }
        }
        val result = ask("""{"kind":"heart_rate","hours":720}""")
        assertFalse(result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
        val doc = requireNotNull(result.structured).jsonObject
        assertEquals("heart_rate", doc["kind"]?.jsonPrimitive?.content)
        assertEquals(false, doc["data"]?.jsonObject?.get("available")?.jsonPrimitive?.boolean)
    }

    @Test fun locationUsesNewestValidCoarsePositionAndBothClocks() {
        val good = CachedPosition(95, 5, 31.23456, -122.98765, 12f)
        val invalid = listOf(good.copy(time = 101), good.copy(time = 2), good.copy(elapsedAge = 300),
            good.copy(elapsedAge = -1), good.copy(lat = Double.NaN), good.copy(accuracy = -4f))
        val empty = positionReport(invalid, 50, 100)
        assertEquals(false, empty["available"]?.jsonPrimitive?.boolean)
        assertFalse("latitude" in empty)
        val report = positionReport(invalid + good + good.copy(time = 82, elapsedAge = 18, lat = 0.0), 50, 100)
        assertEquals(31.23, report.getValue("latitude").jsonPrimitive.double, 0.00001)
        assertEquals(-122.99, report.getValue("longitude").jsonPrimitive.double, 0.00001)
        assertEquals(1500, report.getValue("accuracy_m").jsonPrimitive.intOrNull ?: report.getValue("accuracy_m").jsonPrimitive.float.toInt())
    }

    private val changes = sequenceOf(
        UsageChange("A", 1, true, "first"), UsageChange("A", 50, true, "second"),
        UsageChange("A", 54, false, "first"), UsageChange("A", 60, false, "second"),
        UsageChange("B", 65, true), UsageChange("", 80, false), UsageChange("C", 87, true),
        UsageChange("C", 89, true), UsageChange("D", 101, true))

    @Test fun foregroundTimeClipsAtBoundariesAndDeduplicatesActivities() {
        val rows = usageReport(changes, ActivityQuery(ActivityKind.USAGE, 1, 3), 40, 100).getValue("apps").jsonArray
        assertEquals(listOf(20L, 15L, 13L), rows.map { it.jsonObject.getValue("foreground_ms").jsonPrimitive.long })
    }

    @Test fun recentReturnsLastResumePerAppAndHonorsLimit() {
        val rows = usageReport(changes, ActivityQuery(ActivityKind.RECENT, 1, 2), 40, 100).getValue("apps").jsonArray
        assertEquals(listOf("C", "B"), rows.map { it.jsonObject.getValue("package").jsonPrimitive.content })
        assertEquals(89L, rows.first().jsonObject.getValue("last_resumed_ms").jsonPrimitive.long)
    }

    @Test(expected = CancellationException::class) fun cancellationPropagates() {
        reader = { _, _, _ -> throw CancellationException("stop") }
        ask("""{"kind":"location"}""")
    }
}
