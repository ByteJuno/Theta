package io.github.bytejuno.thetacore.memory

import android.app.Application
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class BriefInputTest {
    @get:Rule val dir = TemporaryFolder()
    private val now = Instant.parse("2026-12-30T21:00:00Z").toEpochMilli()
    private val zone = ZoneId.of("UTC")
    private val hour = 3_600_000L
    private val policy = BriefPolicy(enabled = true, sources = setOf(BriefSource.CHAT), model = true,
        start = 0, stop = 23, budget = 4, inputLimit = 1_000)
    private fun data(at: Long, text: String = "Travel plans") = listOf(BriefSignal(BriefSource.CHAT, at, text))

    @Test fun oldStorageAndBounds() {
        val old = """{
            "policy":{"enabled":false,"sources":[],"topics":[],"preference":"","model":false,"budget":1,"start":8,"stop":21},
            "briefings":[],"day":"","used":0,"last":0,"mutedUntil":0,"revision":0
        }"""
        assertEquals(BriefBook(), BriefBook.decode(old))
        for (n in listOf(999, 1_000_001)) {
            assertThrows(IllegalArgumentException::class.java) { policy.copy(inputLimit = n) }
            assertNull(n.toString().briefInputLimit())
        }
        assertEquals(1_000, "1000".briefInputLimit())
        assertEquals(1_000_000, "1000000".briefInputLimit())
    }

    @Test fun utf8EstimateFitsExactlyAndOnlyExpiresAtTheRollingBoundary() {
        val book = BriefBook(policy, inputs = listOf(BriefInput(now, 996, false)))
        val reserved = requireNotNull(book.reserveInput(now, "🐱"))
        assertEquals(BriefInput(now, 4, true), reserved.inputs.last())
        assertNull(book.reserveInput(now, "🐱!"))
        assertNull(reserved.reserveInput(now - hour, "x"))
        assertNull(reserved.reserveInput(now + 24 * hour - 1, "x"))
        assertEquals(1, requireNotNull(reserved.reserveInput(now + 24 * hour, "x")).inputs.size)
        assertEquals(reserved, BriefBook.decode(reserved.encode()))
        assertFalse("\"inputs\"" in reserved.encode(export = true))
    }

    @Test fun chargeIsDurableBeforeDispatchAndRepeatedUsageIsNotAddedTwice() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy)
        val first = requireNotNull(store.generate(now, zone, { data(now) }) { prompt ->
            val pending = BriefStore(dir.root).read()
            assertEquals(BriefInput(now, prompt.encodeToByteArray().size, true), pending.inputs.single())
            assertFalse("Travel plans" in pending.encode())
            reportInputTokens(12); reportInputTokens(990); reportInputTokens(990); reportInputTokens(0)
            "Summary"
        })
        assertEquals("Summary", first.summary)
        store.forget(first.id)
        val disk = BriefStore(dir.root)
        assertEquals(listOf(BriefInput(now, 990, false)), disk.read().inputs)
        val later = now + 3 * hour
        val second = requireNotNull(disk.generate(later, zone, { data(later) }, manual = true) {
            throw AssertionError("manual check crossed midnight but still has a rolling budget")
        })
        assertEquals(data(later), second.signals)
        assertTrue(second.summary.isEmpty())
        assertEquals(1, disk.read().used)
        assertEquals(1, disk.read().inputs.size)
        val nextDay = now + 24 * hour
        val third = disk.generate(nextDay, zone, { data(nextDay, "More plans") }) { reportInputTokens(66); "Ready" }
        assertEquals("Ready", third?.summary)
        assertEquals(listOf(BriefInput(nextDay, 66, false)), disk.read().inputs)
    }

    @Test fun tooLargeSkipsOnlyTheModelAndDisabledSummariesNeverReserve() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy)
        val long = List(3) { BriefSignal(BriefSource.CHAT, now, "旅行".repeat(100) + it) }
        val note = store.generate(now, zone, { long }) { throw AssertionError("over budget") }
        assertEquals(long, note?.signals)
        assertTrue(store.read().inputs.isEmpty())
        store.configure(policy.copy(model = false))
        val later = now + 4 * hour
        assertNotNull(store.generate(later, zone, { data(later) }) { throw AssertionError("disabled") })
        assertTrue(store.read().inputs.isEmpty())
    }

    @Test fun cancellationAndResetRetainOnlyNonContentCounters() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(preference = "Preferred style"))
        try {
            store.generate(now, zone, { data(now) }) { throw CancellationException() }
            fail("cancel expected")
        } catch (_: CancellationException) { }
        val estimated = store.read().inputs.single()
        assertTrue(estimated.estimated)
        store.forget()
        val disk = BriefStore(dir.root)
        val forgotten = disk.read()
        assertEquals(listOf(estimated), forgotten.inputs)
        assertFalse(forgotten.policy.enabled)
        assertFalse("Preferred style" in forgotten.encode())
        assertFalse("Travel plans" in forgotten.encode())
        assertEquals(1, forgotten.used)
        disk.configure(policy)
        assertFalse(disk.read().canRun(now + hour, zone))
    }

    @Test fun failureAndMissingReceiptKeepOneEstimatePerAttempt() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy.copy(inputLimit = 10_000))
        assertEquals("", store.generate(now, zone, { data(now) }) { error("offline") }?.summary)
        val later = now + 3 * hour
        assertEquals("Done", store.generate(later, zone, { data(later, "New info") }) {
            reportInputTokens(-5); "Done"
        }?.summary)
        val inputs = BriefStore(dir.root).read().inputs
        assertEquals(listOf(now, later), inputs.map { it.time })
        assertTrue(inputs.all { it.estimated && it.tokens > 0 })
    }

    @Test fun preferenceChangeDuringDispatchOnlyReconcilesUsage() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy)
        val changed = policy.copy(inputLimit = 5_000, preference = "Short replies")
        assertNull(store.generate(now, zone, { data(now) }) {
            store.configure(changed)
            reportInputTokens(1187)
            "Stale result"
        })
        val book = BriefStore(dir.root).read()
        assertEquals(changed, book.policy)
        assertEquals(listOf(BriefInput(now, 1187, false)), book.inputs)
        assertTrue(book.notes.isEmpty())
    }

    @Test fun overshootIsCountedAndCannotResurrectARevokedSource() = runBlocking {
        val store = BriefStore(dir.root)
        store.configure(policy)
        store.generate(now, zone, { data(now) }) { reportInputTokens(Long.MAX_VALUE); "Done" }
        assertEquals(Int.MAX_VALUE, store.read().inputs.single().tokens)
        val next = now + 24 * hour
        var allowed = true
        assertNull(store.generate(next, zone, { data(next, "New info") }, allowed = { allowed }) {
            allowed = false; reportInputTokens(123); "Should not save"
        })
        assertEquals(1, store.read().notes.size)
        assertFalse("New info" in store.read().encode())
        assertEquals(listOf(BriefInput(next, 123, false)), store.read().inputs)
    }
}
