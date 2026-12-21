package io.github.bytejuno.thetacore.automation

import android.app.Application
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.provider.ModelRef
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AutomationNotificationTest {
    @Test fun stopActionCancelsItsRunAndCannotCancelSuccessor() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = AndroidAgentStore.open(Files.createTempDirectory("task-stop").toFile(), BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val host = HostToolBridgeRoot(budget).initialize { store }
        val model = object : ModelProvider {
            override fun executionMode(request: ChatRequest) = ModelExecutionMode.GENERATION_ONLY
            override fun chat(request: ChatRequest, auth: Credentials) = flow<ModelEvent> { awaitCancellation() }
        }
        val snapshot = OpenAiRunSnapshot(OpenAiProviderSettings("test", "https://example.invalid/v1", "test"), ApiKeyCredentials("test"))
        val owner = ChatSessionOwner(scope, { host }, { snapshot }, targetForRun = { ModelTarget("test", model, Credentials { "test" }) })
        val task = ScheduledTask(name = "Scheduled", prompt = "Read", model = ModelRef("p", "m"),
            schedule = TaskSchedule(ScheduleKind.DAILY, "UTC", "09:00"))
        suspend fun start() = scope.async { owner.scheduledRuns.run("Read",
            ScheduledChatContext(snapshot, ChatPromptSnapshot(), ChatTaskPresence.None, testArchive()), { true }, {}) }
        suspend fun activeToken() = withTimeout(10_000) {
            owner.state.first { it.activeExecutionIds.isNotEmpty() }.activeExecutionIds.values.single()
        }
        try {
            val first = start()
            val firstId = activeToken()
            val notification = automationForeground(context, task, firstId).notification
            assertEquals(1, notification.actions.size)
            assertEquals(context.getString(R.string.chat_stop), notification.actions.single().title)
            val pending = notification.actions.single().actionIntent
            val stopIntent = shadowOf(pending).savedIntent
            assertEquals(ChatTaskStopReceiver::class.java.name, stopIntent.component!!.className)
            assertEquals(firstId, stopIntent.action)
            // Exercise the receiver's exact execution-id route against the real chat owner.
            owner.stop(stopIntent.getStringExtra(EXECUTION_ID)).join()
            assertEquals(ScheduledStatus.STOPPED, withTimeout(10_000) { first.await() }.status)
            val second = start()
            val secondId = activeToken()
            val next = automationForeground(context, task, secondId).notification.actions.single().actionIntent
            assertNotEquals(pending, next)
            owner.stop(stopIntent.getStringExtra(EXECUTION_ID)).join()
            assertFalse(owner.state.value.active); assertEquals(secondId, owner.state.value.activeExecutionIds.values.single())
            owner.stop(shadowOf(next).savedIntent.getStringExtra(EXECUTION_ID)).join()
            assertEquals(ScheduledStatus.STOPPED, withTimeout(10_000) { second.await() }.status)
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin(); budget.close(); store.close()
        }
    }
}
