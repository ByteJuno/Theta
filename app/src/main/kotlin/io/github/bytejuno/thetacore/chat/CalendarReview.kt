package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.calendar.MAX_CALENDAR_CREATES
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.*

/** Display the same before/after snapshots the calendar service compares at commit. */
internal fun calendarReview(raw: String, strings: UiStrings): String? = runCatching {
    val request = Json.parseToJsonElement(raw).jsonObject
    val changes = request.getValue("changes").jsonArray
    require(changes.size in 1..MAX_CALENDAR_CREATES)
    fun describe(event: JsonObject): String {
        val zone = ZoneId.of(event.getValue("timezone").jsonPrimitive.content)
        val format = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withZone(zone)
        fun time(key: String) = format.format(Instant.ofEpochMilli(event.getValue(key).jsonPrimitive.long))
        val name = event.getValue("title").jsonPrimitive.content
        val id = event.getValue("id").jsonPrimitive.long
        val calendar = event.getValue("calendar_id").jsonPrimitive.long
        val alert = event.getValue("reminders").jsonArray.joinToString { it.jsonPrimitive.int.toString() }
        return buildString {
            appendLine(strings.get(R.string.calendar_review_target, calendar, id, name))
            appendLine(strings.get(R.string.calendar_review_range, time("start_ms"), time("end_ms"), zone.id))
            if (event.getValue("all_day").jsonPrimitive.boolean) appendLine(strings.get(R.string.calendar_review_day))
            for (key in listOf("location", "description")) {
                val value = event.getValue(key).jsonPrimitive.content
                if (value.isNotBlank()) appendLine(value)
            }
            if (alert.isNotEmpty()) appendLine(strings.get(R.string.calendar_review_alert, alert))
        }.trimEnd()
    }
    buildString {
        if (request.getValue("undo").jsonPrimitive.boolean) appendLine(strings.get(R.string.calendar_review_undo))
        if (request["accept_conflicts"]?.jsonPrimitive?.booleanOrNull == true)
            appendLine(strings.get(R.string.calendar_review_conflict))
        changes.forEachIndexed { index, change ->
            val row = change.jsonObject
            val before = row.getValue("before") as? JsonObject
            val after = row.getValue("after") as? JsonObject
            val title = when {
                before == null -> R.string.calendar_review_add
                after == null -> R.string.calendar_review_delete
                else -> R.string.calendar_review_edit
            }
            appendLine(strings.get(title, index + 1))
            if (before != null) appendLine(describe(before))
            if (before != null && after != null) appendLine(strings.get(R.string.calendar_review_after))
            if (after != null) appendLine(describe(after))
            appendLine()
        }
    }.trim()
}.getOrNull()
