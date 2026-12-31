package io.github.bytejuno.thetacore.plugin

import android.app.Application
import android.os.Looper
import org.robolectric.Shadows.shadowOf
import androidx.activity.ComponentActivity
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.plugins.SkillImportDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class SkillUpdateDialogTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun previewCancelReplaceAndNoChangeUseRealInventory() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            MockWebServer().use { server ->
                server.start()
                val activity = controller.get()
                val manager = PluginManager(activity)
                val importer = SkillSourceImporter(githubApiBase = server.url("/api").toString(),
                    githubRawBase = server.url("/raw").toString(), allowInsecureLoopbackForTest = true)
                val choice = mutableStateOf<GitHubSkillChoice?>(null)
                val installed = mutableListOf<String>()
                fun open(commit: String, text: String) {
                    val sha = commit.repeat(40)
                    val tree = "f".repeat(40)
                    server.enqueue(MockResponse.Builder().body("""{"sha":"$sha","commit":{"tree":{"sha":"$tree"}}}""").build())
                    server.enqueue(MockResponse.Builder().body("""{"sha":"$tree","truncated":false,"tree":[{"type":"blob","mode":"100644","path":"demo/SKILL.md"}]}""").build())
                    server.enqueue(MockResponse.Builder().body("# Demo\n\n$text").build())
                    compose.runOnIdle { choice.value = GitHubSkillChoice("org/repo", sha, "demo") }
                    compose.onNodeWithText(activity.getString(R.string.skill_import_fetch)).performClick()
                }
                fun waitLabel(id: Int) {
                    compose.waitUntil(20_000) {
                        compose.onAllNodesWithText(activity.getString(id)).fetchSemanticsNodes().isNotEmpty()
                    }
                }
                fun waitInstalled(count: Int) {
                    // Drive the manager's Dispatchers.Main callbacks as well as the Compose frame clock.
                    compose.waitUntil(20_000) {
                        shadowOf(Looper.getMainLooper()).idle()
                        installed.size == count || compose.onAllNodesWithText(activity.getString(R.string.skill_import_failed, "")
                            .trim(), substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    assertEquals(compose.onAllNodes(isDialog()).printToString(), count, installed.size)
                }
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        ThetaTheme(systemDark = false) {
                            choice.value?.let { selected ->
                                key(selected) {
                                    SkillImportDialog(manager, { choice.value = null },
                                        { installed += it; choice.value = null }, importer, selected)
                                }
                            }
                        }
                    }
                })
                open("a", "original")
                waitLabel(R.string.skill_import_install)
                compose.onNodeWithText(activity.getString(R.string.skill_import_install)).performClick()
                waitInstalled(1)
                val initial = manager.dataInventory.single().state
                assertEquals(1L, initial.version)
                open("b", "updated")
                waitLabel(R.string.skill_update_review)
                compose.onNodeWithText(activity.getString(R.string.skill_update_changed, "SKILL.md")).assertExists()
                compose.onNodeWithText(activity.getString(R.string.skill_update_review)).performClick()
                compose.onNodeWithText(activity.getString(R.string.skill_update_confirm)).assertIsEnabled()
                compose.onNodeWithText(activity.getString(R.string.cancel)).performClick()
                compose.waitForIdle()
                assertEquals(initial, manager.dataInventory.single().state)
                assertEquals(1, installed.size)
                compose.onNodeWithText(activity.getString(R.string.skill_update_review)).performClick()
                compose.onNodeWithText(activity.getString(R.string.skill_update_confirm)).performClick()
                waitInstalled(2)
                val changed = manager.dataInventory.single().state
                assertEquals(2L, changed.version)
                assertEquals("b".repeat(40), changed.githubSkill?.commit)
                open("c", "updated")
                waitLabel(R.string.skill_update_identical)
                compose.onNodeWithText(activity.getString(R.string.skill_update_review)).assertIsNotEnabled()
                assertEquals(changed, manager.dataInventory.single().state)
                assertEquals(9, server.requestCount)
            }
        } finally { controller.pause().stop().destroy() }
    }
}
