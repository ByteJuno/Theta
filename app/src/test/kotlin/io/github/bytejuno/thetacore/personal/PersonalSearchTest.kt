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
