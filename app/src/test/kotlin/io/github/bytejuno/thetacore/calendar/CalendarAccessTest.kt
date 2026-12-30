package io.github.bytejuno.thetacore.calendar

import android.Manifest
import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class CalendarAccessTest {
    @Test fun reviewRendersBothEventsInTheirLocalTimeWithoutTokens() {
        val strings = io.github.bytejuno.thetacore.UiStrings(RuntimeEnvironment.getApplication().resources)
        val original = Appointment(7, 3, "Before", 3600000, 5400000, "Asia/Shanghai", reminders = listOf(15))
        val change = Change(original, original.copy(title = "After")).json()
        val review = requireNotNull(io.github.bytejuno.thetacore.chat.calendarReview(
            """{"ticket":"sensitive","changes":[$change],"undo":false,"accept_conflicts":true}""", strings))
        assertTrue(review.contains("Before") && review.contains("After"))
        assertTrue(review.contains("09:00") && review.contains("09:30"))
        assertFalse(review.contains("sensitive"))
        assertNull(io.github.bytejuno.thetacore.chat.calendarReview("{}", strings))
    }

    @Test fun approvalShowsAllThirtyRowsForCreationAndUndo() {
        val strings = io.github.bytejuno.thetacore.UiStrings(RuntimeEnvironment.getApplication().resources)
        for (undo in listOf(false, true)) {
            val changes = (1..30).joinToString { i ->
                val event = Appointment(if (undo) i.toLong() else 0L, 3, "Row [$i]", 3600000, 5400000, "UTC")
                (if (undo) Change(event, null) else Change(null, event)).json().toString()
            }
            val review = requireNotNull(io.github.bytejuno.thetacore.chat.calendarReview(
                """{"ticket":"private-ticket","changes":[$changes],"undo":$undo}""", strings))
            for (i in 1..30) assertTrue(review.contains("Row [$i]"))
            assertFalse(review.contains("private-ticket"))
        }
    }

    @Test fun androidGrantAloneIsInsufficientAndRevocationTakesEffectImmediately() {
        val app = RuntimeEnvironment.getApplication()
        val shadow = shadowOf(app)
        val store = AndroidAgendaStore(app)
        shadow.grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        assertFalse(store.permitted(false))
        app.setAgendaAllowed(false, true)
        assertTrue(store.permitted(false))
        assertFalse(store.permitted(true))
        app.setAgendaAllowed(true, true)
        assertTrue(store.permitted(true))
        shadow.denyPermissions(Manifest.permission.READ_CALENDAR)
        assertFalse(store.permitted(true))
        assertFalse(store.permitted(false))
        shadow.grantPermissions(Manifest.permission.READ_CALENDAR)
        app.setAgendaAllowed(false, false)
        app.setAgendaAllowed(false, true)
        assertFalse(store.permitted(true))
    }
}
