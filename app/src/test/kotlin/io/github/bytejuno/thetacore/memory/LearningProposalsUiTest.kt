package io.github.bytejuno.thetacore.memory

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.openTestStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class LearningProposalsUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test
    fun memoryScreenOpensProposalsInboxAndApprovesMemoryProposal() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val dir = Files.createTempDirectory("theta-proposals-ui").toFile()
        val agentStore = openTestStore(dir.resolve("agent").apply { mkdirs() })
        try {
            val proposalStore = LearningProposalStore(dir.resolve("prefs").apply { mkdirs() })
            runBlocking {
                proposalStore.enqueue(
                    LearningProposal(
                        kind = LearningProposalKind.MEMORY_ADD,
                        title = "Tea preference",
                        content = "Prefers jasmine tea in the afternoon",
                        category = "preferences",
                        rationale = "User mentioned it twice",
                    ),
                )
            }
            val coordinator = LearningProposalCoordinator(
                store = proposalStore,
                memoryStore = { agentStore.memories },
                cacheDir = dir.resolve("cache"),
                installSkillZip = {},
            )
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                MaterialTheme {
                    MemoryContent(
                        store = agentStore.memories,
                        back = {},
                        resolveSessionTitle = { null },
                        proposals = coordinator,
                    )
                }
            }
            rule.onNodeWithText(activity.getString(R.string.memory_tab_manage)).performScrollTo().performClick()
            rule.waitUntil(10_000) {
                rule.onAllNodesWithTag(MemoryUiKeys.PROPOSALS_LINK).fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText(activity.getString(R.string.learning_proposals_title)).performScrollTo().performClick()
            rule.waitUntil(10_000) {
                rule.onAllNodesWithText("Prefers jasmine tea in the afternoon").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag(MemoryUiKeys.PROPOSAL_APPROVE).performScrollTo().performClick()
            rule.waitUntil(10_000) {
                runBlocking { proposalStore.read().pendingCount == 0 }
            }
            assertTrue(agentStore.memories.search().any { it.content == "Prefers jasmine tea in the afternoon" })
        } finally {
            controller.pause().stop().destroy()
            agentStore.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun proposalsScreenRejectsSkillProposalAndMovesItToHistory() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val dir = Files.createTempDirectory("theta-proposals-reject-ui").toFile()
        val agentStore = openTestStore(dir.resolve("agent").apply { mkdirs() })
        try {
            val proposalStore = LearningProposalStore(dir.resolve("prefs").apply { mkdirs() })
            runBlocking {
                proposalStore.enqueue(
                    LearningProposal(
                        kind = LearningProposalKind.SKILL_CREATE,
                        title = "Meeting Recap",
                        skillSlug = "meeting-recap",
                        skillDescription = "Summarize meeting notes",
                        skillMarkdown = "---\nname: \"Meeting Recap\"\ndescription: \"Summarize meeting notes\"\n---\n\n# Steps\n",
                    ),
                )
            }
            var installed = false
            val coordinator = LearningProposalCoordinator(
                store = proposalStore,
                memoryStore = { agentStore.memories },
                cacheDir = dir.resolve("cache"),
                installSkillZip = { installed = true },
            )
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                MaterialTheme {
                    LearningProposalsScreen(coordinator = coordinator, onBack = {})
                }
            }
            rule.waitUntil(10_000) {
                rule.onAllNodesWithText("Meeting Recap").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithTag(MemoryUiKeys.PROPOSAL_REJECT).performScrollTo().performClick()
            rule.waitUntil(10_000) {
                runBlocking { proposalStore.read().proposals.single().status == ProposalStatus.REJECTED }
            }
            assertFalse(installed)
        } finally {
            controller.pause().stop().destroy()
            agentStore.close()
            dir.deleteRecursively()
        }
    }
}
