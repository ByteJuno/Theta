package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.sdk.*
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ChatScheduledRecoveryUiTest {
    @get:Rule val rule = createEmptyComposeRule()
    @Test fun englishRecoveryRequiresConfirmationAndUsesCallIdentity() = recovery(1f, false)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseLargeFontRecoveryKeepsConfirmationReachable() = recovery(2f, true)

    private fun recovery(scale: Float, dark: Boolean) {
        val store = AndroidAgentStore.open(Files.createTempDirectory("scheduled-recovery-ui").toFile(), BundledSQLiteDriver())
        val budget = PluginExecutionBudget()
        val tool = object : Tool {
            override val id = "clock"
            override val spec = ToolSpec(id, "Fixture", buildJsonObject { put("type", "object") }, risk = ToolRisk.READ,
                exclusiveResource = "resource")
            override suspend fun call(args: JsonObject, env: ToolEnv) = ToolResult("Unknown result", effect = ToolEffect.UNKNOWN)
        }
        val host = runBlocking { HostToolBridgeRoot(budget, tool).initialize { store } }
        val definition = host.catalog.freeze("run").values.single { it.toolKey == "host/clock" }
        val input = InvocationInput(BindingValue("test", "request", null, 0, null, UUID.randomUUID().toString()),
            "chain", "session", "run", "step", 0, "{}", definition, true, Risk.READ)
        runBlocking { host.prepare(input); host.dispatch(input.binding.callId); host.runBridge().awaitTerminal(input.binding.callId) }
        val record = host.ledger.get(input.binding.callId)!!
        val recovery = ScheduledToolRecovery(
            record = record,
            request = RecoveryRequest(
                id = "rec-${record.callId}",
                callId = record.callId,
                revision = record.revision,
            ),
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var state by mutableStateOf(ChatState(loading = false, sessionId = "session", scheduledRecoveries = listOf(recovery)))
            var result: Triple<String, String, RecoveryResolution>? = null
            val view = ComposeView(activity); activity.setContentView(view)
            view.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        ScheduledRecoveryCards(state) { call, request, resolution -> result = Triple(call, request, resolution) }
                    }
                }
            } }
            val title = activity.getString(R.string.automation_review_effects)
            rule.waitUntil(10_000) { rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText(activity.getString(R.string.chat_verified_clear)).performScrollTo().assertIsDisplayed().performClick()
            assertNull(result)
            rule.onNodeWithText(activity.getString(R.string.cancel)).performClick()
            assertNull(result)
            rule.onNodeWithText(activity.getString(R.string.chat_accept_unknown)).performScrollTo().assertIsDisplayed().performClick()
            rule.onNodeWithText(activity.getString(R.string.checkpoint_confirm)).assertIsDisplayed().performClick()
            assertEquals(Triple(input.binding.callId, recovery.request.id, RecoveryResolution.ACCEPTED_UNCERTAINTY), result)
            rule.runOnIdle { state = state.copy(active = true) }
            rule.onNodeWithText(title).assertDoesNotExist()
            rule.runOnIdle { state = state.copy(active = false, scheduledRecoveries = emptyList()) }
            rule.onNodeWithText(title).assertDoesNotExist()
        } finally { controller.pause().stop().destroy(); budget.close(); store.close() }
    }
}
