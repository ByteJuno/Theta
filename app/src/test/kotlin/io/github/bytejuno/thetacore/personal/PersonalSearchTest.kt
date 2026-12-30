package io.github.bytejuno.thetacore.personal

import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PersonalSearchTest {
    private var open = true
    private var reads = 0
    private var load: (PersonalQuery) -> List<PersonalHit> = { emptyList() }
    private val tool = PersonalSearch(object : PersonalStore {
        override fun allowed(source: PersonalSource) = open
        override fun find(query: PersonalQuery): List<PersonalHit> {
            reads++
            return load(query)
        }
    })
    private fun invoke(raw: String = """{"source":"contacts","query":"Lee"}""", background: Boolean = false) =
        runBlocking { tool.call(Json.parseToJsonElement(raw).jsonObject, ToolEnv("r", "s", "c", background, { _, _ -> })) }

    @Test fun cannotReadWithNoGrantOrUnattended() {
        assertTrue(invoke(background = true).isError)
        open = false
        assertTrue(invoke().isError)
        assertEquals(0, reads)
    }

    @Test fun rejectsBroadMalformedOrAmbiguousRequestsBeforeReading() {
        listOf("{}", """{"source":"sms","query":"test"}""", """{"source":"audio","query":"   "}""",
            """{"source":"calls","query":"a","package":"com.app"}""", """{"source":"images","query":"a","package":"../"}""",
            """{"source":"contacts","query":"a","limit":0}""", """{"source":"contacts","query":"a","limit":16}""",
            """{"source":"contacts","query":"a","limit":"3"}""", """{"source":"contacts","query":"a\u202eb"}""",
            """{"source":"images","query":"a","path":"secret"}""").forEach { assertTrue(it, invoke(it).isError) }
        assertEquals(0, reads)
    }

    @Test fun narrowSourcesCannotBeRetargetedOrUsedUnattended() {
        for (source in listOf("qq_chat_images", "wechat_chat_images", "recordings")) {
            assertTrue(invoke("""{"source":"$source","query":"note"}""", background = true).isError)
        }
        assertTrue(invoke("""{"source":"wechat_chat_images","query":"abc","package":"com.tencent.mobileqq"}""").isError)
        assertTrue(invoke("""{"source":"qq_chat_images","query":"abc","package":"com.other"}""").isError)
        assertEquals(0, reads)
        load = { q -> assertEquals("com.tencent.mobileqq", q.owner); emptyList() }
        assertFalse(invoke("""{"source":"qq_chat_images","query":"abc"}""").isError)
    }

    @Test fun noKeywordRequiresExplicitModeAndBothBoundsWithinOneWeek() {
        val range = """"start_time":"2026-12-01T00:00Z","end_time":"2026-12-08T00:00Z""""
        val requests = listOf(
            """{"source":"downloads",$range}""",
            """{"source":"calls","time_only":true}""",
            """{"source":"calls","time_only":"true",$range}""",
            """{"source":"calls","time_only":false,$range}""",
            """{"source":"calls","time_only":true,"query":"x",$range}""",
            """{"source":"calls","time_only":true,"query":"",$range}""",
            """{"source":"contacts","time_only":true,$range}""",
            """{"source":"calls","time_only":true,"start_time":"2026-12-01T00:00Z"}""",
            """{"source":"calls","time_only":true,"end_time":"2026-12-01T00:00Z"}""",
            """{"source":"files","time_only":true,"start_time":"2026-12-01T00:00Z","end_time":"2026-12-08T00:00:00.001Z"}""",
        )
        for (request in requests) assertTrue(request, invoke(request).isError)
        val valid = """{"source":"calls","time_only":true,$range}"""
        assertTrue(invoke(valid, background = true).isError)
        open = false
        assertTrue(invoke(valid).isError)
        assertEquals(0, reads)
    }

    @Test fun timeOnlyHonorsAttributionPaginationAndInclusiveExclusiveBounds() {
        val raw = """{"source":"wechat_chat_images","time_only":true,"start_time":"2026-12-01T08:00+08:00",
            "end_time":"2026-12-08T00:00Z","limit":2,"offset":3,"sort":"oldest"}"""
        load = { q ->
            assertTrue(q.timeOnly)
            assertEquals("com.tencent.mm", q.owner)
            assertEquals(3, q.offset)
            assertTrue(q.oldestFirst)
            val start = requireNotNull(q.window.start)
            val end = requireNotNull(q.window.end)
            listOf(null, start - 1, start, end - 1, end).mapIndexed { index, stamp ->
                PersonalHit("$index", "picture", null, stamp, q.owner)
            }
        }
        val result = invoke(raw)
        assertEquals(ToolEffect.NONE, result.effect)
        val doc = requireNotNull(result.structured).jsonObject
        assertEquals(JsonPrimitive(true), doc["time_only"])
        assertEquals(listOf("2", "3"), doc.getValue("records").jsonArray.map { it.jsonObject.getValue("record").jsonPrimitive.content })
        load = { open = false; listOf(PersonalHit("1", "hidden", null, it.window.start)) }
        assertNull(invoke(raw).structured)
    }

    @Test fun invalidTimeAndPagingFailBeforeReading() {
        for (extra in listOf(
            """"start_time":"2026-12-01T00:00:00"""",
            """"end_time":"2026-02-29T00:00:00Z"""",
            """"start_time":"2026-12-02T00:00Z","end_time":"2026-12-01T00:00Z"""",
            """"start_time":"2026-12-01T08:00+08:00","end_time":"2026-12-01T00:00Z"""",
            """"sort":"random"""", """"offset":101""", """"offset":"2"""", """"offset":-1""",
        )) assertTrue(extra, invoke("""{"source":"images","query":"Abc",$extra}""").isError)
        assertTrue(invoke("""{"source":"contacts","query":"A","sort":"oldest"}""").isError)
        assertTrue(invoke("""{"source":"contacts","query":"A","start_time":"2026-12-01T00:00Z"}""").isError)
        assertEquals(0, reads)
    }

    @Test fun parsesTimeOffsetsAndFiltersProviderRowsBeforeDisclosure() {
        val first = parsePersonalTimestamp("2026-12-01T00:00:00Z")
        val last = first + 2000
        load = { query ->
            assertEquals(PersonalTimeWindow(first, last), query.window)
            assertEquals(2, query.offset)
            assertTrue(query.oldestFirst)
            listOf(null, first - 1, first, last - 1, last).mapIndexed { index, time ->
                PersonalHit("$index", "Abc", null, time)
            }
        }
        val reply = invoke("""{"source":"files","query":"Abc","offset":2,"sort":"oldest",
            "start_time":"2026-12-01T08:00:00+08:00","end_time":"2026-12-01T00:00:02.000Z"}""")
        val doc = requireNotNull(reply.structured).jsonObject
        assertEquals(2, doc.getValue("offset").jsonPrimitive.int)
        assertEquals(listOf(first, last - 1), doc.getValue("records").jsonArray.map {
            it.jsonObject.getValue("time_ms").jsonPrimitive.long
        })
    }

    @Test fun mediaBoundsRoundUpAndPageStaysBounded() {
        val window = PersonalTimeWindow(1001, 3000)
        assertEquals(listOf("date >= ?" to "2", "date < ?" to "3"), window.selection("date", seconds = true))
        assertEquals(listOf("date >= ?" to "1001", "date < ?" to "3000"), window.selection("date", seconds = false))
        val page = PersonalPage(PersonalQuery(PersonalSource.FILES, "A", 2, null, offset = 1))
        listOf(3L, null, 5L, 2L, 1L, 4L).forEachIndexed { index, time -> page.add(PersonalHit("$index", "A", null, time)) }
        assertEquals(listOf(4L, 3L), page.results().map { it.timeMs })
    }

    @Test fun revocationDuringQueryDiscardsRows() {
        load = { open = false; listOf(PersonalHit("1", "secret", null, null)) }
        val result = invoke()
        assertTrue(result.isError)
        assertFalse(result.toString().contains("secret"))
        assertNull(result.structured)
    }

    @Test fun outputIsBoundedAttributedAndReadOnly() {
        load = {
            assertEquals("com.album", it.owner)
            assertEquals("Lee", it.keyword)
            List(25) { PersonalHit("12", "Lee".repeat(80), "d".repeat(255) + "🚴", 123, "com.album") }
        }
        val result = invoke("""{"source":"images","package":"com.album","query":" Lee ","limit":2}""")
        assertFalse(result.isError)
        assertEquals(ToolEffect.NONE, result.effect)
        val doc = requireNotNull(result.structured).jsonObject
        assertTrue(doc.getValue("untrusted").jsonPrimitive.boolean)
        assertEquals("images", doc.getValue("source").jsonPrimitive.content)
        val rows = doc.getValue("records").jsonArray
        assertEquals(2, rows.size)
        val row = rows.first().jsonObject
        assertEquals(128, row.getValue("title").jsonPrimitive.content.length)
        assertEquals(255, row.getValue("detail").jsonPrimitive.content.length)
        assertEquals(123L, row.getValue("time_ms").jsonPrimitive.long)
        assertEquals("com.album", row.getValue("package").jsonPrimitive.content)
    }

    @Test fun providerErrorIsRedacted() {
        load = { throw SecurityException("sensitive number") }
        val result = invoke()
        assertTrue(result.isError)
        assertFalse(result.toString().contains("sensitive number"))
    }

    @Test(expected = CancellationException::class) fun cancellationPropagates() {
        load = { throw CancellationException("stop") }
        invoke()
    }
}
