package io.github.bytejuno.thetacore.memory

import android.content.Context
import androidx.work.*
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.protocol.ContentPart
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.calendar.AndroidAgendaStore
import io.github.bytejuno.thetacore.calendar.displayInstant
import io.github.bytejuno.thetacore.chat.documentExportText
import io.github.bytejuno.thetacore.notification.NotificationRuntime
import io.github.bytejuno.thetacore.web.*
import kotlinx.serialization.json.*
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val WORK = "theta-focus-briefings"
internal suspend fun ThetaApplication.scheduleBriefings() = withContext(Dispatchers.IO) {
    val policy = briefings.read().policy
    val manager = WorkManager.getInstance(this@scheduleBriefings)
    if (policy.enabled && policy.sources.isNotEmpty()) {
        val work = PeriodicWorkRequestBuilder<BriefingWorker>(1, TimeUnit.HOURS).build()
        manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, work)
    } else manager.cancelUniqueWork(WORK)
    Unit
}

class BriefingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val host = applicationContext as? ThetaApplication ?: return Result.failure()
        return try {
            host.checkBriefings()
            Result.success()
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { Result.failure() }
    }
}

internal suspend fun ThetaApplication.checkBriefings(manual: Boolean = false): Brief? = withContext(Dispatchers.IO) {
    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val tools = hostTools()
    val memories = requireNotNull(tools.sessionStore).memories
    val colorMemory by lazy { ColorMemorySource(this@checkBriefings, tools.catalog) }
    briefings.generate(now, zone, manual = manual, collect = { policy ->
        val signals = mutableListOf<BriefSignal>()
        for (source in policy.sources) {
            try {
                when (source) {
                    BriefSource.WEB -> Unit // Network work is deferred until the slot has been reserved.
                    BriefSource.COLOROS -> signals.addAll(colorMemory.read(now))
                    BriefSource.CHAT -> {
                        val store = requireNotNull(hostTools().sessionStore)
                        for (preview in store.recentSessionPreviews(10)) {
                            val time = preview.updatedAtMillis ?: continue
                            if (time < now - 86_400_000L || preview.groupId != null) continue
                            // The shared reader excludes stories, delegated, unattended and running sessions.
                            val messages = chat.memoryConversation(preview.sessionId)?.messages ?: continue
                            if (messages.lastOrNull()?.role != Role.ASSISTANT) continue
                            messages.takeLast(6).filter { it.role == Role.USER && it.taskEventId == null }.forEach { msg ->
                                val text = msg.parts.filterIsInstance<ContentPart.Text>().joinToString("\n") { documentExportText(it.text) }
                                signals.add(BriefSignal(source, time, text))
                            }
                        }
                    }
                    BriefSource.MEMORY -> {
                        val store = requireNotNull(hostTools().sessionStore).memories
                        if (store.enabled()) store.search(limit = 50, requireEnabled = true).forEach {
                            signals.add(BriefSignal(source, it.updatedAt, it.content))
                        }
                    }
                    BriefSource.NOTIFICATION -> NotificationRuntime.history(this@checkBriefings).recent(40)?.forEach {
                        signals.add(BriefSignal(source, it.postedAtEpochMs, it.appName + " · " + it.title))
                    }
                    BriefSource.CALENDAR -> {
                        val agenda = AndroidAgendaStore(this@checkBriefings)
                        if (agenda.permitted(false)) agenda.instances(now, now + 86_400_000L, 50, "").forEach {
                            signals.add(BriefSignal(source, displayInstant(it.start, it.allDay, zone), it.title))
                        }
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { signals.removeAll { it.source == source } }
        }
        signals
    }, research = { topic ->
        val saved = WebRuntime.settings(this@checkBriefings).read()
        check(!saved.unreadable)
        val config = saved.value ?: WebSearchSettings.default()
        val response = WebHttp().request(searchRequest(config, topic, 3), redirects = false)
        searchResults(config.backend, response, 3).getValue("results").jsonArray.map { item ->
            val row = item.jsonObject
            fun field(name: String) = row[name]?.jsonPrimitive?.contentOrNull.orEmpty()
            BriefSignal(BriefSource.WEB, now, listOf(field("title"), field("snippet"))
                .filter { it.isNotBlank() }.joinToString(" · "), field("url"))
        }
    }, allowed = { source ->
        when (source) {
            BriefSource.COLOROS -> colorMemory.available()
            BriefSource.CALENDAR -> AndroidAgendaStore(this@checkBriefings).permitted(false)
            BriefSource.MEMORY -> hostTools().sessionStore?.memories?.enabled() == true
            BriefSource.NOTIFICATION -> NotificationRuntime.history(this@checkBriefings).recent(1) != null
            else -> true
        }
    }, suppresses = memories::suppresses, complete = { input -> completeMemory(this@checkBriefings, input, 640) })
}

internal const val BRIEF_MIME = "application/json"
internal const val BRIEF_MODE = "wt"
internal const val BRIEF_FILENAME = "theta-briefings.json"
internal const val BRIEF_LINE = "\n"
internal const val BRIEF_PARAGRAPH = "\n\n"
