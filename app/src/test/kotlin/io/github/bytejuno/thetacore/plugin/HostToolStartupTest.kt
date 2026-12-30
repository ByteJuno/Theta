package io.github.bytejuno.thetacore.plugin

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.chat.ImageAttachments
import io.github.bytejuno.thetacore.memory.LEARNING_PROPOSE_TOOL_KEY
import io.github.bytejuno.thetacore.memory.LearningProposalStore
import io.github.bytejuno.thetacore.memory.LearningProposalTool
import io.github.bytejuno.thetacore.memory.memoryTools
import io.github.bytejuno.thetacore.plugin.tools.AndroidScreenBackend
import io.github.bytejuno.thetacore.plugin.tools.HostImageGenerationTool
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.screen.ScreenRuntime
import io.github.bytejuno.thetacore.utility.androidUtilityTools
import io.github.bytejuno.thetacore.web.WebRuntime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HostToolStartupTest {
    @Test fun productionHostToolsInitializeAndFreezeCatalog() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val directory = Files.createTempDirectory("theta-host-startup")
        val budget = PluginExecutionBudget()
        try {
            AndroidAgentStore.open(directory.toFile(), BundledSQLiteDriver()).use { store ->
                val service = HostToolBridgeRoot(budget).initialize(
                    screenBackend = AndroidScreenBackend(app),
                    imageTool = { HostImageGenerationTool(ImageAttachments((it as AndroidAgentStore).privateImages)) },
                    skillReader = { _, _, _ -> "" },
                    activeSkillPackages = { emptySet() },
                    rootTool = RootRuntime.tool(app),
                    webTools = WebRuntime.tools(app),
                    screenTools = ScreenRuntime.tools(app),
                    utilityTools = androidUtilityTools(app),
                    notificationTool = io.github.bytejuno.thetacore.notification.recentNotificationsTool(app),
                    memoryTools = { memoryTools(app, it) },
                    conversationTools = { io.github.bytejuno.thetacore.chat.conversationHistoryTools(it) },
                    learningTool = LearningProposalTool(LearningProposalStore(directory.toFile())),
                ) { store }
                val keys = service.catalog.freeze("startup-check").values.mapTo(linkedSetOf()) { it.toolKey }
                for (expected in listOf(
                    "host/clock",
                    "host/root_shell",
                    "host/web_fetch",
                    "host/web_search",
                    "host/screen_capture",
                    "host/screen_ui_tree",
                    "host/app_list",
                    "host/screen_tap",
                    "host/screen_long_press",
                    "host/screen_swipe",
                    "host/screen_key",
                    "host/app_launch",
                    "host/screen_input_text",
                    "host/clipboard_read",
                    "host/notifications_recent",
                    "host/clipboard_write",
                    "host/device_open_url",
                    "host/device_status",
                    "host/device_flashlight",
                    "host/device_alarm",
                    "host/personal_activity",
                    "host/personal_search",
                    "host/device_settings",
                    "host/next_alarm",
                    "host/calendar_query",
                    "host/calendar_apply",
                    "host/device_volume",
                    "host/app_info",
                    "host/memory_search",
                    "host/memory_save",
                    "host/memory_delete",
                    LEARNING_PROPOSE_TOOL_KEY,
                    "host/conversation_search",
                    "host/conversation_read",
                    "host/screen_info",
                    "host/blob_read",
                    "host/skill_read",
                    INSTALLED_SKILLS,
                    "host/generate_image",
                )) {
                    assertTrue("Missing host tool $expected in $keys", expected in keys)
                }
            }
        } finally {
            budget.close()
            directory.toFile().deleteRecursively()
        }
    }
}
