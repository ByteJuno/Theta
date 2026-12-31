package io.github.bytejuno.thetacore.calendar

import io.github.bytejuno.thetacore.sdk.*
import java.time.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CalendarServiceTest {
    private class Store : AgendaStore {
        var read = true
        var write = true
        var fail = false
        private var nextId = 100L
        val rows = mutableMapOf<Long, Appointment>()
        override fun permitted(write: Boolean) = read && (!write || this.write)
        var sources = listOf(Agenda(1, "Local", true), Agenda(2, "Shared", false))
        override fun calendars() = sources
        override fun event(id: Long) = rows[id]
        var lookup: (Appointment, Long) -> Long? = { _, _ -> null }
        override fun occurrenceEnd(event: Appointment, start: Long) = lookup(event, start)
        override fun instances(start: Long, end: Long, limit: Int, filter: String) =
            rows.values.filter { it.start < end && it.end > start && it.title.contains(filter) }.take(limit)
        override fun search(query: AgendaSearch) = AgendaPage(query).apply {
            rows.values.filter { row ->
                row.start < query.end && row.end > query.start &&
                    listOf(row.title, row.location, row.description).any { it.contains(query.keyword, true) }
            }.forEach(::add)
        }.rows()
        override fun apply(changes: List<Change>) = changes.map { change ->
            check(!fail)
            val before = change.before
            val after = change.after
            if (before != null) rows.remove(before.id)
            after?.let {
                val id = before?.id ?: nextId++
                rows[id] = it.copy(id = id)
                id
            }
        }
    }
    private val store = Store()
    private val clock = object : Clock() {
        var now = Instant.parse("2025-03-09T12:00:00Z")
        override fun instant() = now
        override fun getZone() = ZoneId.of("America/New_York")
        override fun withZone(zone: ZoneId) = Clock.fixed(now, zone)
    }
    private val service = AgendaService(store, clock)
    private fun json(input: String) = Json.parseToJsonElement(input).jsonObject
    private fun preview(events: String) = service.query("A", json("""{"action":"preview","events":[$events]}"""))
    private val create = """{"operation":"create","calendar_id":1,"title":"Walk","start_ms":1000,"end_ms":3000,"reminders":[10,5]}"""
    private val delete = """{"operation":"delete","id":100}"""
    private fun accept(p: JsonObject, conflicts: Boolean = false) = buildJsonObject {
        listOf("ticket", "changes", "undo").forEach { put(it, p.getValue(it)) }
        put("accept_conflicts", conflicts)
    }
    private fun rejected(block: () -> Unit) {
        try { block(); fail("Expected rejection") }
        catch (_: IllegalArgumentException) { } catch (_: IllegalStateException) { }
    }

    @Test fun readByIdKeepsRecurrenceSeparateFromTheSelectedOccurrence() {
        val series = Appointment(100, 1, "Walk", 1000, 0, "UTC", editable = false,
            rule = "FREQ=WEEKLY;BYDAY=SA", recurrenceDates = "20300201T120000Z", hasEnd = false)
        store.rows[100] = series
        fun read(extra: String = "") = service.query("A", json("""{"action":"read","id":100$extra}"""))
        val first = read()
        assertEquals(JsonNull, first["end_ms"])
        assertEquals(JsonPrimitive(series.rule), first["rrule"])
        assertEquals(JsonPrimitive(series.recurrenceDates), first["rdate"])
        assertEquals(JsonPrimitive(true), first["recurring"])
        assertFalse(first.containsKey("occurrence"))
        store.lookup = { event, start -> if (event == series && start == 7000L) 8000L else null }
        val actual = read(""","occurrence_start_ms":7000""")
        assertEquals(JsonPrimitive(true), actual["occurrence"])
        assertEquals(JsonPrimitive(false), actual["editable"])
        assertEquals(JsonPrimitive(7000), actual["start_ms"])
        assertEquals(JsonPrimitive(8000), actual["end_ms"])
        assertEquals(JsonPrimitive(1000), actual["event_start_ms"])
        rejected { read(""","occurrence_start_ms":6000""") }
        rejected { read(""","occurrence_start_ms":"7000" """) }
        rejected { read(""","occurrence_start_ms":-1""") }
        rejected { service.query("A", json("""{"action":"search","occurrence_start_ms":7000}""")) }
        rejected { preview(delete) }
        rejected { preview("""{"operation":"update","id":100,"title":"Changed"}""") }
        assertEquals(series, store.rows[100])
    }

    @Test fun readFailsClosedIfTheOccurrenceOrPermissionChanges() {
        val event = Appointment(100, 1, "Walk", 1000, 3000, "UTC", editable = false, originalId = 90)
        store.rows[100] = event
        val args = json("""{"action":"read","id":100,"occurrence_start_ms":1000}""")
        assertEquals(JsonPrimitive(90), event.json()["original_id"])
        store.lookup = { _, _ -> 999L }
        rejected { service.query("A", args) }
        store.lookup = { _, _ -> store.rows[100] = event.copy(title = "Changed"); 3000L }
        rejected { service.query("A", args) }
        store.lookup = { _, _ -> store.read = false; 3000L }
        rejected { service.query("A", args) }
    }

    @Test fun longRecurrenceIsBoundedAndSingleEventsKeepTheirShape() {
        val event = Appointment(100, 1, "Walk", 1000, 3000, "UTC")
        assertFalse(event.json().keys.any { it in setOf("recurring", "rrule", "rdate", "original_id", "occurrence") })
        val data = event.copy(recurrenceDates = "20260101,".repeat(100), editable = false).json()
        assertEquals(512, data.getValue("rdate").jsonPrimitive.content.length)
        assertEquals(JsonPrimitive(true), data["recurrence_truncated"])
    }

    @Test fun dailyRangeUsesLocalMidnightAndHandlesDstAndUtcDates() {
        val today = agendaWindow(json("{}"), clock)
        val tomorrow = agendaWindow(json("""{"day":"tomorrow"}"""), clock)
        assertEquals(23 * 3600_000L, today.last - today.first + 1)
        assertEquals(today.last + 1, tomorrow.first)
        assertEquals(today.first, displayInstant(Instant.parse("2025-03-09T00:00:00Z").toEpochMilli(), true, clock.zone))
        rejected { agendaWindow(json("""{"day":"today","start_ms":1,"end_ms":10}"""), clock) }
        val yearEnd = 1L + 366 * ONE_DAY_MS
        val accepted = agendaWindow(json("""{"start_ms":1,"end_ms":$yearEnd}"""), clock)
        assertEquals(366 * ONE_DAY_MS, accepted.last - accepted.first + 1)
        val beyond = yearEnd + 1
        rejected { agendaWindow(json("""{"start_ms":1,"end_ms":$beyond}"""), clock) }
    }

    @Test fun mixedBatchAndUndoPreserveEditableFields() {
        service.commit("A", accept(preview(create)))
        val original = store.rows.getValue(100)
        assertEquals(listOf(5, 10), original.reminders)
        val other = create.replace("1000", "4000").replace("3000", "5000")
        val p = preview("""{"operation":"update","id":100,"title":"Hike"},$other""")
        assertEquals("Walk", store.rows.getValue(100).title)
        val result = service.commit("A", accept(p))
        assertEquals(ToolEffect.APPLIED, result.effect)
        assertEquals("Hike", store.rows.getValue(100).title)
        assertEquals(2, store.rows.size)
        val undo = result.structured!!.jsonObject.getValue("undo_preview").jsonObject
        assertEquals(ToolEffect.APPLIED, service.commit("A", accept(undo)).effect)
        assertEquals(listOf(original), store.rows.values.toList())
        val removed = service.commit("A", accept(preview(delete)))
        assertTrue(store.rows.isEmpty())
        service.commit("A", accept(removed.structured!!.jsonObject.getValue("undo_preview").jsonObject))
        assertEquals(original.copy(id = 102), store.rows.values.single())
    }

    @Test fun changesAreBoundToSessionAndBodyAndExpireAndCannotBeReplayed() {
        val p = accept(preview(create))
        rejected { service.commit("B", p) }
        rejected { service.commit("A", JsonObject(p + ("changes" to JsonArray(emptyList())))) }
        rejected { service.commit("A", JsonObject(p + ("undo" to JsonPrimitive(true)))) }
        assertTrue(store.rows.isEmpty())
        service.commit("A", p)
        rejected { service.commit("A", p) }
        val stale = accept(preview(delete))
        clock.now = clock.now.plusSeconds(600)
        rejected { service.commit("A", stale) }
        assertEquals(1, store.rows.size)
    }

    @Test fun newConflictsAndChangedTargetsRequireNewPreview() {
        val first = preview(create)
        val stale = preview(create)
        service.commit("A", accept(first))
        rejected { service.commit("A", accept(stale, true)) }
        val collision = preview(create)
        rejected { service.commit("A", accept(collision)) }
        service.commit("A", accept(collision, true))
        val removal = preview(delete)
        store.rows[100] = store.rows.getValue(100).copy(description = "Edited elsewhere")
        rejected { service.commit("A", accept(removal)) }
        assertEquals(2, store.rows.size)
    }

    @Test fun rejectMalformedEventsUnsupportedCalendarsAndDuplicateTargets() {
        rejected { preview(create.replace("1000", "3000")) }
        rejected { preview(create.replace(":1,", ":2,")) }
        rejected { preview(create.replace("[10,5]", "[-1]")) }
        rejected { preview(create.replace("1000", "\"1000\"")) }
        rejected { preview(create.replace("\"title\"", "\"all_day\":true,\"title\"")) }
        rejected { preview(List(11) { create }.joinToString()) }
        service.commit("A", accept(preview(create)))
        rejected { preview("$delete,$delete") }
        store.rows[100] = store.rows.getValue(100).copy(editable = false)
        rejected { preview(delete) }
    }

    @Test fun deniedWriteAndUncertainProviderResultAreDistinct() = runBlocking {
        val (reader, writer) = calendarTools(service)
        val env = ToolEnv("run", "A", "call", false, { _, _ -> })
        assertEquals(ToolRisk.READ, reader.spec.risk)
        assertEquals(ToolRisk.DEVICE_CONTROL, writer.spec.risk)
        val request = accept(preview(create))
        val background = ToolEnv("run", "A", "call", true, { _, _ -> })
        assertTrue(writer.call(request, background).isError)
        assertTrue(store.rows.isEmpty())
        store.write = false
        assertEquals(ToolEffect.NONE, writer.call(request, env).effect)
        store.read = false
        assertTrue(reader.call(json("{}"), env).isError)
        store.write = true
        assertEquals(ToolEffect.NONE, writer.call(request, env).effect)
        store.read = true
        store.fail = true
        assertEquals(ToolEffect.UNKNOWN, writer.call(request, env).effect)
        assertEquals(ToolEffect.NONE, writer.call(request, env).effect)
    }

    private fun batch(count: Int, calendar: Long? = null) = buildJsonObject {
        put("action", "batch_create")
        calendar?.let { put("calendar_id", it) }
        putJsonArray("events") {
            repeat(count) { i ->
                addJsonObject {
                    put("title", "Event $i")
                    put("start_ms", 1000L + 4000 * i)
                    put("end_ms", 3000L + 4000 * i)
                    putJsonArray("reminders") { add(i) }
                }
            }
        }
    }

    @Test fun thirtyCreatesArePreviewedAndUndoneTogetherWithoutWeakeningApproval() = runBlocking {
        val (reader, writer) = calendarTools(service)
        val env = ToolEnv("run", "A", "call", false, { _, _ -> })
        val preview = reader.call(batch(30), env)
        assertEquals(ToolEffect.NONE, preview.effect)
        val ticket = requireNotNull(preview.structured).jsonObject
        val changes = ticket.getValue("changes").jsonArray
        assertEquals(30, changes.size)
        assertEquals("Event 29", changes.last().jsonObject.getValue("after").jsonObject.getValue("title").jsonPrimitive.content)
        val request = accept(ticket)
        rejected { service.commit("B", request) }
        rejected { service.commit("A", JsonObject(request + ("changes" to JsonArray(changes.dropLast(1))))) }
        assertTrue(writer.call(request, ToolEnv("run", "A", "call", true, { _, _ -> })).isError)
        assertTrue(store.rows.isEmpty())
        val done = writer.call(request, env)
        assertEquals(ToolEffect.APPLIED, done.effect)
        assertEquals(30, store.rows.size)
        assertTrue(store.rows.values.all { it.calendar == 1L })
        assertEquals(listOf(29), store.rows.getValue(129).reminders)
        val undo = requireNotNull(done.structured).jsonObject.getValue("undo_preview").jsonObject
        assertEquals(30, undo.getValue("changes").jsonArray.size)
        assertEquals(ToolEffect.APPLIED, writer.call(accept(undo), env).effect)
        assertTrue(store.rows.isEmpty())
        rejected { service.commit("A", request) }
    }

    @Test fun batchCreationRequiresAnUnambiguousWritableCalendarAndValidatesEveryRow() {
        rejected { service.query("A", batch(0)) }
        rejected { service.query("A", batch(31)) }
        rejected { service.query("A", batch(1, 2)) }
        val base = batch(3, 1)
        for (extra in listOf("""{"operation":"delete","id":100}""", """{"operation":"update","id":101}""",
            create.replace(":1,", ":2,"), create.replace("3000", "10"), create.replace("1000", "null"))) {
            val items = JsonArray(base.getValue("events").jsonArray + json(extra))
            rejected { service.query("A", JsonObject(base + ("events" to items))) }
        }
        store.sources = store.sources + Agenda(3, "Also writable", true)
        rejected { service.query("A", batch(1)) }
        val selected = service.query("A", batch(1, 3))
        store.sources = store.sources.dropLast(1)
        rejected { service.commit("A", accept(selected)) }
        store.sources = List(100) { Agenda(it.toLong() + 1, "Calendar", it == 0) }
        rejected { service.query("A", batch(1)) }
        assertTrue(store.rows.isEmpty())
    }

    @Test fun finalEventInLargeBatchParticipatesInConflictAndStalePreviewChecks() {
        val stale = service.query("A", batch(30))
        store.rows[1] = Appointment(1, 1, "Conflict", 117000L, 119000L, "UTC")
        rejected { service.commit("A", accept(stale, true)) }
        val fresh = service.query("A", batch(30))
        assertEquals(1, fresh.getValue("conflict_count").jsonPrimitive.int)
        rejected { service.commit("A", accept(fresh)) }
        assertEquals(1, store.rows.size)
        assertEquals(ToolEffect.APPLIED, service.commit("A", accept(fresh, true)).effect)
        assertEquals(31, store.rows.size)
    }

    @Test fun listsReadsAndSearchesWithExplicitLimits() {
        assertEquals(2, service.query("A", json("""{"action":"calendars"}""")).getValue("calendars").jsonArray.size)
        service.commit("A", accept(preview("$create,$create"), true))
        val hit = service.query("A", json("""{"start_ms":50,"end_ms":5000,"query":"Wal","limit":1}"""))
        assertTrue(hit.getValue("more").jsonPrimitive.boolean)
        assertEquals(1, hit.getValue("events").jsonArray.size)
        assertFalse("description" in hit.toString())
        assertEquals("Walk", service.query("A", json("""{"action":"read","id":100}""")).getValue("title").jsonPrimitive.content)
    }
    @Test fun pagesMatchedEventsWithStableTiesAndKeepsNotesOutOfSummaries() {
        val rows = listOf(3L to 1_000L, 2L to 2_000L, 1L to 2_000L, 4L to 3_000L)
        rows.forEach { (id, at) ->
            store.rows[id] = Appointment(id, 1, "Meeting", at, at + 5, "UTC",
                description = if (id == 4L) "unrelated" else "Private Voucher")
        }
        fun find(extra: String = "") = service.query("A", json(
            """{"start_ms":1,"end_ms":5000,"query":"voucher","limit":2$extra}"""))
        fun ids(page: JsonObject) = page.getValue("events").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.long }
        val first = find(",\"sort\":\"newest\"")
        assertEquals(listOf(1L, 2L), ids(first))
        assertEquals(2, first.getValue("next_offset").jsonPrimitive.int)
        assertTrue(first.getValue("more").jsonPrimitive.boolean)
        assertFalse("Private Voucher" in first.toString())
        val second = find(",\"sort\":\"newest\",\"offset\":2")
        assertEquals(listOf(3L), ids(second))
        assertFalse(second.getValue("more").jsonPrimitive.boolean)
        assertFalse("next_offset" in second)
        assertEquals(listOf(3L, 1L), ids(find()))
        assertTrue(ids(find(",\"offset\":10000")).isEmpty())
        for (invalid in listOf(",\"offset\":-1", ",\"offset\":10001", ",\"offset\":\"2\"", ",\"sort\":\"random\"")) {
            rejected { find(invalid) }
        }
    }

}
