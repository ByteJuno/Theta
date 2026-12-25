package io.github.bytejuno.thetacore.memory

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.AgentDatabase
import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.automation.TaskToolGroup
import io.github.bytejuno.thetacore.chat.builtinTitleForKey
import io.github.bytejuno.thetacore.chat.chatDefinitions
import io.github.bytejuno.thetacore.chat.timelineToolIconRes
import io.github.bytejuno.thetacore.chat.toolTimelineArgPreview
import io.github.bytejuno.thetacore.plugin.HostToolBridgeRoot
import io.github.bytejuno.thetacore.plugin.PluginDataCatalog
import io.github.bytejuno.thetacore.plugin.PluginExecutionBudget
import io.github.bytejuno.thetacore.plugin.SelectedPluginData
import io.github.bytejuno.thetacore.plugin.openTestStore
import io.github.bytejuno.thetacore.plugin.readSkill
import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolRisk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class LearningProposalTest {
    private val env = ToolEnv("run-1", "session-1", "call-1", false, { _, _ -> })
    private fun args(json: String) = Json.parseToJsonElement(json).jsonObject
    private fun conversation() = listOf(
        message(Role.USER, textPart("Always summarize weekly notes into three bullet points.")),
        message(Role.ASSISTANT, textPart("Got it, I will follow that weekly digest structure.")),
    )

    @Test
    fun storeDeduplicatesPersistsAndClearsOnlyResolvedProposals() = runBlocking {
        val dir = Files.createTempDirectory("theta-proposals-store").toFile()
        try {
            val store = LearningProposalStore(dir)
            assertFalse(store.read().requireApprovalForAutoExtract)
            store.setRequireApprovalForAutoExtract(true)
            assertTrue(store.read().requireApprovalForAutoExtract)

            val first = store.enqueue(
                LearningProposal(
                    kind = LearningProposalKind.MEMORY_ADD,
                    title = "Prefers tea",
                    content = "Prefers green tea",
                    category = "preferences",
                ),
            )
            // Identical pending duplicate coalesces instead of duplicating.
            val dup = store.enqueue(
                LearningProposal(
                    kind = LearningProposalKind.MEMORY_ADD,
                    title = "Prefers tea updated",
                    content = "prefers green tea",
                    category = "PREFERENCES",
                    rationale = "Repeated mention",
                ),
            )
            assertEquals(first.id, dup.id)
            assertEquals(1, store.read().proposals.size)

            val approved = store.enqueue(
                LearningProposal(
                    kind = LearningProposalKind.MEMORY_ADD,
                    title = "Approved item",
                    content = "Uses Kotlin daily",
                    status = ProposalStatus.APPROVED,
                ),
            )
            val failed = store.enqueue(
                LearningProposal(
                    kind = LearningProposalKind.MEMORY_ADD,
                    title = "Retryable item",
                    content = "Needs retry",
                    status = ProposalStatus.FAILED,
                    errorMessage = "temporary failure",
                ),
            )
            assertEquals(3, store.read().proposals.size)

            // Serializer round-trip keeps all fields and flag intact.
            val snapshot = store.read()
            val bytes = ByteArrayOutputStream().also { LearningProposalSerializer.writeTo(snapshot, it) }.toByteArray()
            val decoded = LearningProposalSerializer.readFrom(ByteArrayInputStream(bytes))
            assertEquals(snapshot, decoded)

            // clearResolved removes APPROVED/REJECTED but preserves PENDING and FAILED.
            val cleared = store.clearResolved()
            assertEquals(1, cleared)
            val remainingIds = store.read().proposals.mapTo(mutableSetOf()) { it.id }
            assertTrue(first.id in remainingIds)
            assertTrue(failed.id in remainingIds)
            assertFalse(approved.id in remainingIds)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun extractorApprovalToggleQueuesMutationsAndReflectionProposesSkills() = runBlocking {
        val dir = Files.createTempDirectory("theta-proposals-extract").toFile()
        try {
            AgentDatabase.open(dir.resolve(AgentDatabase.FILE_NAME).toPath(), BundledSQLiteDriver()).use { db ->
                val memoryStore = MemoryStore(db)
                val existing = memoryStore.save("Likes dark mode", "preferences")
                val proposals = LearningProposalStore(dir.resolve("prefs").apply { mkdirs() })
                proposals.setRequireApprovalForAutoExtract(true)

                val extractor = MemoryExtractor(
                    store = memoryStore,
                    complete = {
                        """{"actions":[
                            {"action":"ADD","content":"Works in Beijing timezone","category":"profile","importance":4,"rationale":"Mentioned directly"},
                            {"action":"UPDATE","id":"${existing.id}","content":"Strongly prefers dark mode","importance":5},
                            {"action":"UPSERT_BLOCK","block_key":"preferences","content":"Dark mode, concise Chinese replies"}
                        ]}"""
                    },
                    proposals = proposals,
                )
                val autoResult = extractor.afterAssistantTurn("session-a", conversation())
                assertEquals(0, autoResult.changed)
                assertEquals(3, autoResult.proposed)
                // Nothing was written directly to MemoryStore yet.
                assertEquals(1, memoryStore.usage().count)
                assertNull(memoryStore.getBlock("preferences"))
                assertEquals(3, proposals.read().pendingCount)

                // Reflection mode queues reusable Skill proposals while filtering secrets.
                val reflector = MemoryExtractor(
                    store = memoryStore,
                    complete = {
                        """{"actions":[
                            {"action":"PROPOSE_SKILL","slug":"weekly-digest","name":"Weekly Digest","description":"Format weekly notes into three concise bullets.","markdown":"# Weekly Digest\n\n1. Highlights\n2. Risks\n3. Next week","rationale":"Repeated user workflow"},
                            {"action":"PROPOSE_SKILL","slug":"bad-secret","name":"Leak","description":"Bad","markdown":"api_key=sk-secret-123"}
                        ]}"""
                    },
                    recentSessions = { listOf(MemoryConversation("session-b", conversation())) },
                    proposals = proposals,
                )
                val reflectResult = reflector.reviewRecentSessionsToProposals()
                assertEquals(0, reflectResult.changed)
                assertEquals(1, reflectResult.proposed)
                val skillProposal = proposals.read().proposals.single { it.kind == LearningProposalKind.SKILL_CREATE }
                assertEquals("weekly-digest", skillProposal.skillSlug)
                assertEquals("Weekly Digest", skillProposal.title)
                assertTrue(skillProposal.skillMarkdown.contains("name: \"Weekly Digest\""))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun coordinatorApprovesEditsRejectsAndInstallsSkillIntoDataCatalog() = runBlocking {
        val dir = Files.createTempDirectory("theta-proposals-coord").toFile()
        try {
            AgentDatabase.open(dir.resolve(AgentDatabase.FILE_NAME).toPath(), BundledSQLiteDriver()).use { db ->
                val memoryStore = MemoryStore(db)
                val proposalStore = LearningProposalStore(dir.resolve("prefs").apply { mkdirs() })
                val catalog = PluginDataCatalog(dir.resolve("plugins").apply { mkdirs() }, THETA_API_LEVEL)
                var installedSelection: SelectedPluginData? = null
                val coordinator = LearningProposalCoordinator(
                    store = proposalStore,
                    memoryStore = { memoryStore },
                    cacheDir = dir.resolve("cache"),
                    existingSkillVersion = { id -> installedSelection?.takeIf { it.manifest.id == id }?.manifest?.versionCode },
                    installSkillZip = { file ->
                        val staged = catalog.stage(file.inputStream())
                        installedSelection = catalog.install(staged, staged.sha256, true)
                    },
                )

                // 1. MEMORY_ADD with user edit
                val add = proposalStore.enqueue(
                    LearningProposal(
                        kind = LearningProposalKind.MEMORY_ADD,
                        title = "Draft fact",
                        content = "Prefers tea",
                        category = "general",
                    ),
                )
                val approvedAdd = coordinator.approve(add.id, editedContent = "Prefers oolong tea", editedCategory = "drinks")
                assertEquals(ProposalStatus.APPROVED, approvedAdd.status)
                val savedMemory = memoryStore.get(requireNotNull(approvedAdd.appliedRef))!!
                assertEquals("Prefers oolong tea", savedMemory.content)
                assertEquals("drinks", savedMemory.category)

                // 2. MEMORY_UPDATE + MEMORY_BLOCK + SKILL_CREATE via approveAllPending
                val upd = proposalStore.enqueue(
                    LearningProposal(
                        kind = LearningProposalKind.MEMORY_UPDATE,
                        title = "Update tea",
                        content = "Prefers roasted oolong tea",
                        category = "drinks",
                        targetMemoryId = savedMemory.id,
                    ),
                )
                val blk = proposalStore.enqueue(
                    LearningProposal(
                        kind = LearningProposalKind.MEMORY_BLOCK,
                        title = "user_profile",
                        content = "Android developer in UTC+8",
                        blockKey = "user_profile",
                    ),
                )
                val skill = proposalStore.enqueue(
                    LearningProposal(
                        kind = LearningProposalKind.SKILL_CREATE,
                        title = "Weekly Digest",
                        skillSlug = "weekly-digest",
                        skillDescription = "Summarize weekly progress into 3 bullets.",
                        skillMarkdown = "# Weekly Digest\n\nSummarize highlights, blockers, and next steps.",
                    ),
                )
                val (ok, fail) = coordinator.approveAllPending()
                assertEquals(3, ok)
                assertEquals(0, fail)
                assertEquals("Prefers roasted oolong tea", memoryStore.get(savedMemory.id)!!.content)
                assertEquals("Android developer in UTC+8", memoryStore.getBlock("user_profile")!!.content)

                val selected = requireNotNull(installedSelection)
                assertEquals("skill.learned.weekly_digest", selected.manifest.id)
                assertEquals(1L, selected.manifest.versionCode)
                val skillText = catalog.readSkill(selected, "skill.learned.weekly_digest/weekly-digest", "SKILL.md")
                assertTrue(skillText.contains("Summarize highlights, blockers, and next steps."))

                // 3. MEMORY_DELETE
                val del = proposalStore.enqueue(
                    LearningProposal(
                        kind = LearningProposalKind.MEMORY_DELETE,
                        title = "Remove tea",
                        targetMemoryId = savedMemory.id,
                    ),
                )
                assertEquals(ProposalStatus.APPROVED, coordinator.approve(del.id).status)
                assertNull(memoryStore.get(savedMemory.id))

                // 4. Reject leaves MemoryStore untouched
                val rejected = proposalStore.enqueue(
                    LearningProposal(
                        kind = LearningProposalKind.MEMORY_ADD,
                        title = "Unwanted",
                        content = "Do not save",
                    ),
                )
                assertEquals(ProposalStatus.REJECTED, coordinator.reject(rejected.id)!!.status)
                assertEquals(0, memoryStore.usage().count)

                // 5. Secret-bearing edit fails closed into FAILED status so user can edit and retry
                val secretTest = proposalStore.enqueue(
                    LearningProposal(
                        kind = LearningProposalKind.MEMORY_ADD,
                        title = "Safe draft",
                        content = "Safe content",
                    ),
                )
                val failed = coordinator.approve(secretTest.id, editedContent = "my password is 123456")
                assertEquals(ProposalStatus.FAILED, failed.status)
                assertNotNull(failed.errorMessage)
                val retried = coordinator.approve(secretTest.id, editedContent = "Safe revised content")
                assertEquals(ProposalStatus.APPROVED, retried.status)
                assertEquals("Safe revised content", memoryStore.get(retried.appliedRef!!)!!.content)
                assertNotNull(upd); assertNotNull(blk); assertNotNull(skill)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun learningProposalToolEnforcesSecretsScopeAndRoleplayVisibility() = runBlocking {
        val dir = Files.createTempDirectory("theta-proposals-tool").toFile()
        val budget = PluginExecutionBudget()
        try {
            val proposalStore = LearningProposalStore(dir.resolve("prefs").apply { mkdirs() })
            val tool = LearningProposalTool(proposalStore)
            assertEquals(ToolRisk.WRITE, tool.spec.risk)
            assertEquals("host/learning", tool.spec.exclusiveResource)
            assertTrue("learning_propose" in TaskToolGroup.MEMORY_WRITE.tools)
            assertEquals(R.string.chat_builtin_learning_propose, builtinTitleForKey(LEARNING_PROPOSE_TOOL_KEY))
            assertEquals(R.drawable.ic_settings_memory, timelineToolIconRes(LEARNING_PROPOSE_TOOL_KEY))
            assertEquals(
                "propose_skill · Weekly Digest",
                toolTimelineArgPreview(LEARNING_PROPOSE_TOOL_KEY, """{"action":"propose_skill","name":"Weekly Digest"}"""),
            )

            // Propose a reusable Skill
            val skillRes = tool.call(
                args("""{"action":"propose_skill","slug":"standup-notes","name":"Standup Notes","description":"Format daily standups.","markdown":"# Standup\n\nYesterday / Today / Blockers","rationale":"Used daily"}"""),
                env,
            )
            assertFalse(skillRes.isError)
            assertEquals(ToolEffect.APPLIED, skillRes.effect)
            assertEquals("skill.learned.standup_notes", skillRes.structured!!.jsonObject["plugin_id"]!!.jsonPrimitive.content)

            // Propose a memory and profile block
            val memRes = tool.call(args("""{"action":"propose_memory","content":"Prefers concise diff summaries","category":"work"}"""), env)
            assertFalse(memRes.isError)
            val blkRes = tool.call(args("""{"action":"propose_profile_block","block_key":"active_context","content":"Working on Theta skill import"}"""), env)
            assertFalse(blkRes.isError)

            // List pending
            val listRes = tool.call(args("""{"action":"list_pending"}"""), env)
            assertFalse(listRes.isError)
            assertEquals(ToolEffect.NONE, listRes.effect)
            assertEquals(3, listRes.structured!!.jsonObject["proposals"]!!.jsonArray.size)

            // Secret rejection
            val secretRes = tool.call(
                args("""{"action":"propose_skill","slug":"bad","name":"Bad","description":"d","markdown":"Bearer super-secret-token"}"""),
                env,
            )
            assertTrue(secretRes.isError)
            assertEquals("SECRET_REJECTED", secretRes.structured!!.jsonObject["code"]!!.jsonPrimitive.content)

            // Hidden in story/roleplay mode, exposed in standard assistant mode
            openTestStore(dir.resolve("agent").apply { mkdirs() }).use { agentStore ->
                val service = HostToolBridgeRoot(budget).initialize(learningTool = tool) { agentStore }
                val storyKeys = service.chatDefinitions("story-run", story = true).map { it.toolKey }
                val normalKeys = service.chatDefinitions("normal-run", story = false).map { it.toolKey }
                assertFalse(LEARNING_PROPOSE_TOOL_KEY in storyKeys)
                assertTrue(LEARNING_PROPOSE_TOOL_KEY in normalKeys)
            }
        } finally {
            budget.close()
            dir.deleteRecursively()
        }
    }
}
