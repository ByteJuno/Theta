package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.notification.NotificationHistory
import io.github.bytejuno.thetacore.notification.RecentNotification
import io.github.bytejuno.thetacore.provider.ModelRef
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.time.Instant
import java.time.LocalTime

class TaskEventTriggerTest {

    private class EventRecordingScheduler : TaskScheduler {
        val scheduled = mutableListOf<Triple<ScheduledTask, String, Boolean>>()
        val events = mutableListOf<Triple<ScheduledTask, String, String>>()
        val cancelled = mutableListOf<String>()
        val withdrawn = mutableListOf<Pair<String, String>>()

        override suspend fun enqueue(task: ScheduledTask, token: String, at: Long, trial: Boolean) {
            scheduled += Triple(task, token, trial)
        }

        override suspend fun enqueueEvent(task: ScheduledTask, token: String, eventContext: String) {
            events += Triple(task, token, eventContext)
        }

        override suspend fun cancelTrial(id: String, token: String) {
            withdrawn += id to token
        }

        override suspend fun cancel(id: String) {
            cancelled += id
        }
    }

    private fun eventTask(trigger: TaskEventTrigger, zone: String = "UTC", quiet: QuietHours? = null) = ScheduledTask(
        name = "Event Watcher",
        prompt = "Summarize what happened",
        schedule = TaskSchedule(ScheduleKind.DAILY, zone, DEFAULT_EVENT_PLACEHOLDER_TIME, quiet = quiet),
        model = ModelRef("provider", "model"),
        trigger = trigger,
        delivery = TaskDelivery.IMPORTANT,
        notebook = TaskNotebook(carryResult = true),
    )

    @Test fun chargingAndBatteryHysteresisRulesMatchOnlyExpectedEdges() {
        val plugged = TaskEventTrigger(EventTriggerKind.CHARGING, TriggerEdge.CONNECTED, cooldownMinutes = 0)
        assertTrue(plugged.matches(AutomationEvent(EventTriggerKind.CHARGING, TriggerEdge.CONNECTED)))
        assertFalse(plugged.matches(AutomationEvent(EventTriggerKind.CHARGING, TriggerEdge.DISCONNECTED)))

        val lowBattery = TaskEventTrigger(EventTriggerKind.BATTERY_LEVEL, TriggerEdge.AT_OR_BELOW, batteryPercent = 20, cooldownMinutes = 0)
        assertTrue(lowBattery.matches(AutomationEvent(EventTriggerKind.BATTERY_LEVEL, TriggerEdge.AT_OR_BELOW, batteryPercent = 20), previousBatteryPercent = 21))
        assertFalse(lowBattery.matches(AutomationEvent(EventTriggerKind.BATTERY_LEVEL, TriggerEdge.AT_OR_BELOW, batteryPercent = 19), previousBatteryPercent = 20))
        assertFalse(lowBattery.matches(AutomationEvent(EventTriggerKind.BATTERY_LEVEL, TriggerEdge.AT_OR_BELOW, batteryPercent = 25), previousBatteryPercent = 30))
        assertTrue(lowBattery.matches(AutomationEvent(EventTriggerKind.BATTERY_LEVEL, TriggerEdge.AT_OR_BELOW, batteryPercent = 15), previousBatteryPercent = null))

        val highBattery = TaskEventTrigger(EventTriggerKind.BATTERY_LEVEL, TriggerEdge.AT_OR_ABOVE, batteryPercent = 80, cooldownMinutes = 0)
        assertTrue(highBattery.matches(AutomationEvent(EventTriggerKind.BATTERY_LEVEL, TriggerEdge.AT_OR_ABOVE, batteryPercent = 80), previousBatteryPercent = 79))
        assertFalse(highBattery.matches(AutomationEvent(EventTriggerKind.BATTERY_LEVEL, TriggerEdge.AT_OR_ABOVE, batteryPercent = 85), previousBatteryPercent = 80))
    }

    @Test fun networkBluetoothNotificationAndForegroundAppFiltersWork() {
        val wifiConnect = TaskEventTrigger(EventTriggerKind.NETWORK, TriggerEdge.CONNECTED, networkTransport = NetworkTransportFilter.WIFI, cooldownMinutes = 0)
        assertTrue(wifiConnect.matches(AutomationEvent(EventTriggerKind.NETWORK, TriggerEdge.CONNECTED, networkTransport = NetworkTransportFilter.WIFI)))
        assertFalse(wifiConnect.matches(AutomationEvent(EventTriggerKind.NETWORK, TriggerEdge.CONNECTED, networkTransport = NetworkTransportFilter.CELLULAR)))
        assertFalse(wifiConnect.matches(AutomationEvent(EventTriggerKind.NETWORK, TriggerEdge.DISCONNECTED, networkTransport = NetworkTransportFilter.WIFI)))

        val anyNet = TaskEventTrigger(EventTriggerKind.NETWORK, TriggerEdge.DISCONNECTED, networkTransport = NetworkTransportFilter.ANY, cooldownMinutes = 0)
        assertTrue(anyNet.matches(AutomationEvent(EventTriggerKind.NETWORK, TriggerEdge.DISCONNECTED, networkTransport = NetworkTransportFilter.CELLULAR)))

        val btPods = TaskEventTrigger(EventTriggerKind.BLUETOOTH, TriggerEdge.CONNECTED, textContains = "AirPods", cooldownMinutes = 0)
        assertTrue(btPods.matches(AutomationEvent(EventTriggerKind.BLUETOOTH, TriggerEdge.CONNECTED, deviceName = "My airpods Pro")))
        assertFalse(btPods.matches(AutomationEvent(EventTriggerKind.BLUETOOTH, TriggerEdge.CONNECTED, deviceName = "Car Audio")))

        val notif = TaskEventTrigger(EventTriggerKind.NOTIFICATION, packageFilter = "com.tencent.mm, com.slack", textContains = "urgent", cooldownMinutes = 0)
        assertTrue(notif.matches(AutomationEvent(EventTriggerKind.NOTIFICATION, packageName = "com.tencent.mm", title = "Boss", text = "URGENT deploy")))
        assertFalse(notif.matches(AutomationEvent(EventTriggerKind.NOTIFICATION, packageName = "com.other", title = "Boss", text = "URGENT deploy")))
        assertFalse(notif.matches(AutomationEvent(EventTriggerKind.NOTIFICATION, packageName = "com.slack", title = "Chat", text = "Lunch?")))

        val incompleteApp = TaskEventTrigger(EventTriggerKind.FOREGROUND_APP, packageFilter = " , ")
        assertFalse(incompleteApp.isConfigurationComplete())
        assertFalse(incompleteApp.matches(AutomationEvent(EventTriggerKind.FOREGROUND_APP, packageName = "com.example.app")))

        val appTrigger = TaskEventTrigger(EventTriggerKind.FOREGROUND_APP, packageFilter = "com.example.alpha, com.example.beta", cooldownMinutes = 0)
        assertTrue(appTrigger.isConfigurationComplete())
        assertTrue(appTrigger.matches(AutomationEvent(EventTriggerKind.FOREGROUND_APP, packageName = "COM.EXAMPLE.BETA")))
        assertFalse(appTrigger.matches(AutomationEvent(EventTriggerKind.FOREGROUND_APP, packageName = "com.example.gamma")))
    }

    @Test fun cooldownMaxTriggersAndQuietHoursGateEvents() {
        val trigger = TaskEventTrigger(EventTriggerKind.CHARGING, TriggerEdge.CONNECTED, cooldownMinutes = 10, maxTriggers = 2)
        val quiet = QuietHours(LocalTime.of(23, 0), LocalTime.of(7, 30))
        // 2026-12-20 12:00:00Z == 20:00 Asia/Shanghai (outside quiet)
        val t0 = Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()
        val ev = AutomationEvent(EventTriggerKind.CHARGING, TriggerEdge.CONNECTED, occurredAtMs = t0)

        assertTrue(trigger.matches(ev, nowMs = t0, lastTriggeredAt = null, triggerCount = 0, quiet = quiet, zone = "Asia/Shanghai"))
        // Within 10 min cooldown -> blocked
        assertFalse(trigger.matches(ev, nowMs = t0 + 9 * 60_000L, lastTriggeredAt = t0, triggerCount = 1, quiet = quiet, zone = "Asia/Shanghai"))
        // At 10 min boundary -> allowed
        assertTrue(trigger.matches(ev, nowMs = t0 + 10 * 60_000L, lastTriggeredAt = t0, triggerCount = 1, quiet = quiet, zone = "Asia/Shanghai"))
        // At maxTriggers -> blocked
        assertFalse(trigger.matches(ev, nowMs = t0 + 20 * 60_000L, lastTriggeredAt = t0, triggerCount = 2, quiet = quiet, zone = "Asia/Shanghai"))
        // 2026-12-20 15:30:00Z == 23:30 Asia/Shanghai (inside quiet) -> blocked
        val quietTime = Instant.parse("2026-12-20T15:30:00Z").toEpochMilli()
        assertFalse(trigger.matches(ev.copy(occurredAtMs = quietTime), nowMs = quietTime, lastTriggeredAt = null, triggerCount = 0, quiet = quiet, zone = "Asia/Shanghai"))
    }

    @Test fun eventPromptContextDelimitsAndBoundsUntrustedPayload() {
        val event = AutomationEvent(
            kind = EventTriggerKind.NOTIFICATION,
            occurredAtMs = Instant.parse("2026-12-20T12:00:00Z").toEpochMilli(),
            packageName = "com.example.mail",
            appName = "Mail",
            title = "Invoice",
            text = "x".repeat(3000),
        )
        val context = event.formatPromptContext("UTC")
        assertTrue(context.startsWith("[System Event Trigger"))
        assertTrue(context.contains("package=com.example.mail"))
        assertTrue(context.length <= MAX_EVENT_CONTEXT_CHARS)

        val combined = combineEventPrompt(context, "Extract amount due")
        assertTrue(combined.endsWith("\n\nExtract amount due"))
        assertEquals("Only task", combineEventPrompt(null, "Only task"))
    }

    @Test fun scheduledTasksEventLifecycleCapStopReenableAndPersistence() = runBlocking {
        val root = Files.createTempDirectory("event-lifecycle").toFile()
        val store = ScheduledTaskStore(root)
        val scheduler = EventRecordingScheduler()
        var clock = Instant.parse("2026-12-20T10:00:00Z").toEpochMilli()
        val tasks = ScheduledTasks(store, scheduler) { clock }

        val trigger = TaskEventTrigger(
            kind = EventTriggerKind.NOTIFICATION,
            packageFilter = "com.example.bank",
            textContains = "alert",
            cooldownMinutes = 10,
            maxTriggers = 2,
        )
        val initial = eventTask(trigger)
        tasks.save(initial)
        assertTrue(scheduler.scheduled.isEmpty())
        val saved = store.read().tasks.single()
        assertTrue(saved.isEventDriven)
        assertNull(saved.nextAt)
        assertFalse(saved.expired)
        assertEquals(R.string.task_event_listening, saved.shortStatus())
        assertEquals(listOf(saved.id), listOf(saved).directory(TaskScope.ACTIVE, "bank alert").map { it.id })

        // Trigger event #1, verify durable persistence survives fresh store reload, then stop/withdraw.
        val matchingEvent = AutomationEvent(
            kind = EventTriggerKind.NOTIFICATION,
            occurredAtMs = clock,
            packageName = "com.example.bank",
            appName = "Bank",
            title = "Security Alert",
            text = "Login detected",
        )
        val token1 = tasks.triggerEvent(saved.id, matchingEvent)
        assertNotNull(token1)
        assertEquals(1, scheduler.events.size)

        val reloaded = ScheduledTaskStore(root).read().tasks.single()
        assertEquals(token1, reloaded.pendingEventToken)
        assertNotNull(reloaded.pendingEventContext)
        assertTrue(reloaded.inProgress)
        assertEquals(R.string.task_center_pending, reloaded.shortStatus())

        assertTrue(tasks.stop(reloaded))
        assertEquals(listOf(saved.id to token1), scheduler.withdrawn)
        val afterStop = store.read().tasks.single()
        assertTrue(afterStop.enabled)
        assertNull(afterStop.pendingEventToken)

        // Cooldown blocks immediate re-trigger, then allows after 10 min.
        assertNull(tasks.triggerEvent(saved.id, matchingEvent))
        clock += 10 * 60_000L
        val token2 = requireNotNull(tasks.triggerEvent(saved.id, matchingEvent.copy(occurredAtMs = clock)))
        val claimed1 = tasks.claim(saved.id, saved.revision, token2, trial = false, event = true) as TaskClaim.Accepted
        assertEquals(1, claimed1.task.triggerCount)
        assertTrue(claimed1.task.enabled)
        assertTrue(TASK_PROGRESS_KEY in claimed1.task.runTools(token2))
        assertTrue(TASK_REPORT_KEY in claimed1.task.runTools(token2))
        val finished1 = requireNotNull(tasks.finish(saved.id, token2, ScheduledOutcome(ScheduledStatus.COMPLETE, "Logged alert")))
        assertEquals(false, finished1.runs.first().trial)

        // Second claim reaches maxTriggers = 2 and auto-pauses.
        clock += 10 * 60_000L
        val token3 = requireNotNull(tasks.triggerEvent(saved.id, matchingEvent.copy(occurredAtMs = clock)))
        val claimed2 = tasks.claim(saved.id, saved.revision, token3, trial = false, event = true) as TaskClaim.Accepted
        assertEquals(2, claimed2.task.triggerCount)
        assertFalse(claimed2.task.enabled)
        assertTrue(claimed2.task.triggerCapReached)
        val capped = requireNotNull(tasks.finish(saved.id, token3, ScheduledOutcome(ScheduledStatus.COMPLETE, "Second alert")))
        assertEquals(R.string.task_event_cap_reached, capped.shortStatus())

        // Re-enabling after reaching cap resets triggerCount back to 0.
        assertTrue(tasks.enable(capped, true))
        val rearmed = store.read().tasks.single()
        assertTrue(rearmed.enabled)
        assertEquals(0, rearmed.triggerCount)
    }

    @Test fun notificationHistoryListenerFiresOnlyWhenReadable() {
        var granted = false
        val history = NotificationHistory(permission = { granted }, initiallyEnabled = false)
        val received = mutableListOf<RecentNotification>()
        history.addListener { received += it }

        val sample = RecentNotification("com.example.chat", "Chat", "Hi", "Message", 1234L, null)
        history.record("k1") { sample }
        assertTrue(received.isEmpty())

        granted = true
        history.record("k2") { sample }
        assertTrue(received.isEmpty())

        history.setEnabled(true)
        history.record("k3") { sample }
        assertEquals(1, received.size)
        assertEquals("com.example.chat", received.single().packageName)
    }

    @Test fun sharedContentTriggerMatchesSourceMimeKeywordAndFormatsContext() {
        val anyShare = TaskEventTrigger(EventTriggerKind.SHARED_CONTENT, cooldownMinutes = 0)
        assertTrue(anyShare.isConfigurationComplete())
        assertTrue(
            anyShare.matches(
                AutomationEvent(
                    kind = EventTriggerKind.SHARED_CONTENT,
                    packageName = "com.android.chrome",
                    mimeType = "text/plain",
                    title = "Article",
                    text = "https://example.com/post",
                ),
            ),
        )

        val mimeAndKeyword = TaskEventTrigger(
            kind = EventTriggerKind.SHARED_CONTENT,
            packageFilter = "image/*, com.android.chrome",
            textContains = "invoice",
            cooldownMinutes = 0,
        )
        assertTrue(
            mimeAndKeyword.matches(
                AutomationEvent(
                    kind = EventTriggerKind.SHARED_CONTENT,
                    packageName = "com.gallery",
                    mimeType = "image/jpeg",
                    title = "March Invoice",
                    text = "[attachments: 1]",
                ),
            ),
        )
        assertTrue(
            mimeAndKeyword.matches(
                AutomationEvent(
                    kind = EventTriggerKind.SHARED_CONTENT,
                    packageName = "com.android.chrome",
                    mimeType = "text/plain",
                    text = "Download invoice pdf",
                ),
            ),
        )
        assertFalse(
            mimeAndKeyword.matches(
                AutomationEvent(
                    kind = EventTriggerKind.SHARED_CONTENT,
                    packageName = "com.other",
                    mimeType = "application/pdf",
                    text = "invoice",
                ),
            ),
        )
        assertFalse(
            mimeAndKeyword.matches(
                AutomationEvent(
                    kind = EventTriggerKind.SHARED_CONTENT,
                    packageName = "com.android.chrome",
                    mimeType = "text/plain",
                    text = "unrelated link",
                ),
            ),
        )

        val built = eventTriggerFromFields(
            kindName = EventTriggerKind.SHARED_CONTENT.name,
            edgeName = TriggerEdge.CONNECTED.name,
            batteryPercent = "20",
            networkTransportName = NetworkTransportFilter.WIFI.name,
            packageFilter = "text/plain",
            textContains = "http",
            cooldownMinutes = "5",
            maxTriggers = "",
        )
        assertNotNull(built)
        assertEquals(EventTriggerKind.SHARED_CONTENT, built?.kind)
        assertEquals("text/plain", built?.packageFilter)
        assertEquals("http", built?.textContains)

        val event = AutomationEvent(
            kind = EventTriggerKind.SHARED_CONTENT,
            occurredAtMs = Instant.parse("2026-12-26T02:00:00Z").toEpochMilli(),
            packageName = "com.android.chrome",
            mimeType = "text/plain",
            title = "Weekly Digest",
            text = "https://example.com/digest",
        )
        val ctx = event.formatPromptContext("UTC")
        assertTrue(ctx.contains("kind=SHARED_CONTENT"))
        assertTrue(ctx.contains("mime_type=text/plain"))
        assertTrue(ctx.contains("package=com.android.chrome"))
        assertTrue(ctx.contains("title=Weekly Digest"))
        assertTrue(ctx.contains("body=https://example.com/digest"))
    }
}
