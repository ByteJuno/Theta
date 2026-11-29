package io.github.bytejuno.thetacore.automation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.chat.ChatSessionOwner
import io.github.bytejuno.thetacore.plugin.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AutomationNavigationTest {
    @get:Rule val rule = createEmptyComposeRule()
    @Test fun handledRequestDoesNotOverrideManualSelectionButNewRequestStillOpens() {
        val store = AndroidAgentStore.open(Files.createTempDirectory("task-navigation").toFile(), BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val host = runBlocking { HostToolBridgeRoot(budget).initialize { store } }
        val owner = ChatSessionOwner(scope, { host }, { error("No model needed") }, diagnostic = { it.printStackTrace() })
        store.createHistory("result").close(); store.createHistory("manual").close()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.intent = automationSessionIntent(activity, "result")
            var shown by mutableStateOf(true)
            // Match MainActivity key(fullChatRequest) and synchronize on actual composed page state.
            var requestVersion by mutableIntStateOf(0)
            val view = ComposeView(activity); activity.setContentView(view)
            view.setContent { MaterialTheme {
                androidx.compose.material3.Text("Page $shown request $requestVersion")
                if (shown) key(requestVersion) { AutomationSessionNavigation(owner) }
            } }
            rule.waitUntil(10_000) { owner.state.value.sessionId == "result" && !activity.intent.hasExtra(AUTOMATION_SESSION) }
            runBlocking { owner.select("manual").join() }
            rule.runOnIdle { shown = false }; rule.waitForIdle()
            rule.runOnIdle { shown = true }; rule.waitForIdle()
            assertEquals("manual", owner.state.value.sessionId)
            rule.onNodeWithText("Page true request 0").assertExists()
            // A new Intent to the same result is a new request, not suppressed by old UI state.
            rule.runOnIdle { shown = false }; rule.waitForIdle()
            rule.runOnIdle { activity.intent = automationSessionIntent(activity, "result"); requestVersion++; shown = true }
            rule.onNodeWithText("Page true request 1").assertExists()
            rule.waitUntil(10_000) { owner.state.value.sessionId == "result" && !activity.intent.hasExtra(AUTOMATION_SESSION) }
        } finally {
            controller.pause().stop().destroy()
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
            budget.close(); store.close()
        }
    }
}
