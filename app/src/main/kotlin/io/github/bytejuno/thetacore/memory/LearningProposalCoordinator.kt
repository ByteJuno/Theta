package io.github.bytejuno.thetacore.memory

import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import io.github.bytejuno.thetacore.plugin.SkillDataZipBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Applies user-approved memory and skill proposals with bounded validation and error isolation. */
internal class LearningProposalCoordinator(
    val store: LearningProposalStore,
    private val memoryStore: suspend () -> MemoryStore,
    private val cacheDir: File,
    private val existingSkillVersion: (String) -> Long? = { null },
    private val installSkillZip: suspend (File) -> Unit,
    private val notices: MemoryNotices? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val gate = Mutex()

    suspend fun approve(
        id: String,
        editedContent: String? = null,
        editedCategory: String? = null,
        editedMarkdown: String? = null,
    ): LearningProposal = gate.withLock {
        val current = store.read().proposals.firstOrNull { it.id == id }
            ?: throw IllegalArgumentException("Proposal not found")
        require(current.status == ProposalStatus.PENDING || current.status == ProposalStatus.FAILED) {
            "Proposal is already resolved"
        }
        val effective = current.copy(
            content = editedContent?.let(MemoryStore::normalize) ?: current.content,
            category = editedCategory?.trim()?.takeIf { it.isNotEmpty() } ?: current.category,
            skillMarkdown = editedMarkdown?.trim()?.takeIf { it.isNotEmpty() } ?: current.skillMarkdown,
        )
        return@withLock try {
            val appliedRef = withContext(Dispatchers.IO) { apply(effective) }
            requireNotNull(store.updateProposal(id) {
                effective.copy(
                    status = ProposalStatus.APPROVED,
                    appliedRef = appliedRef,
                    errorMessage = null,
                    updatedAt = now(),
                )
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireNotNull(store.updateProposal(id) {
                effective.copy(
                    status = ProposalStatus.FAILED,
                    errorMessage = (error.message ?: error.javaClass.simpleName).take(200),
                    updatedAt = now(),
                )
            })
        }
    }

    suspend fun reject(id: String): LearningProposal? = gate.withLock {
        store.updateProposal(id) {
            if (it.status == ProposalStatus.APPROVED) it
            else it.copy(status = ProposalStatus.REJECTED, errorMessage = null, updatedAt = now())
        }
    }

    suspend fun approveAllPending(): Pair<Int, Int> {
        val pending = store.read().proposals.filter { it.status == ProposalStatus.PENDING }
        var approved = 0
        var failed = 0
        for (item in pending) {
            val result = approve(item.id)
            if (result.status == ProposalStatus.APPROVED) approved++ else failed++
        }
        return approved to failed
    }

    private suspend fun apply(proposal: LearningProposal): String? {
        require(!MemoryExtractor.containsSecret(proposal.content) && !MemoryExtractor.containsSecret(proposal.skillMarkdown)) {
            "Proposal contains sensitive secret-like content"
        }
        val memories = memoryStore()
        return when (proposal.kind) {
            LearningProposalKind.MEMORY_ADD -> {
                val saved = memories.writeExtracted(proposal.content) {
                    memories.save(
                        content = proposal.content,
                        category = proposal.category,
                        pinned = proposal.pinned,
                        sourceSessionId = proposal.sourceSessionId,
                        requireEnabled = true,
                        importance = proposal.importance,
                    )
                } ?: error("This content was recently forgotten")
                proposal.sourceSessionId?.let { notices?.entry(it, null, saved) }
                saved.id
            }
            LearningProposalKind.MEMORY_UPDATE -> {
                val targetId = requireNotNull(proposal.targetMemoryId)
                val old = memories.get(targetId)
                val updated = memories.writeExtracted(proposal.content) {
                    memories.update(
                        id = targetId,
                        content = proposal.content,
                        category = proposal.category,
                        importance = proposal.importance,
                        requireEnabled = true,
                    )
                } ?: error("This content was recently forgotten")
                proposal.sourceSessionId?.let { notices?.entry(it, old, updated) }
                updated.id
            }
            LearningProposalKind.MEMORY_DELETE -> {
                val targetId = requireNotNull(proposal.targetMemoryId)
                val old = memories.get(targetId)
                memories.delete(targetId, requireEnabled = true)
                proposal.sourceSessionId?.let { notices?.entry(it, old, null) }
                targetId
            }
            LearningProposalKind.MEMORY_BLOCK -> {
                val key = requireNotNull(proposal.blockKey)
                val old = memories.getBlock(key)
                if (proposal.content.isBlank()) {
                    memories.clearBlock(key, requireEnabled = true)
                } else {
                    memories.writeExtracted(proposal.content) {
                        memories.saveBlock(key, proposal.content, sourceSessionId = proposal.sourceSessionId, requireEnabled = true)
                    } ?: error("This content was recently forgotten")
                }
                proposal.sourceSessionId?.let { notices?.block(it, key, old, memories.getBlock(key)) }
                key
            }
            LearningProposalKind.SKILL_CREATE -> {
                val pluginId = SkillDataZipBuilder.normalizePluginId("skill.learned", proposal.skillSlug)
                val nextVersion = (existingSkillVersion(pluginId) ?: 0L) + 1L
                val markdown = SkillDataZipBuilder.ensureFrontmatter(
                    markdown = proposal.skillMarkdown,
                    fallbackName = proposal.title,
                    fallbackDescription = proposal.skillDescription.ifBlank { proposal.rationale.ifBlank { proposal.title } },
                )
                val zipBytes = SkillDataZipBuilder.buildSingleSkillZip(
                    pluginId = pluginId,
                    packageName = proposal.title,
                    folder = proposal.skillSlug,
                    skillMarkdown = markdown,
                    versionCode = nextVersion,
                )
                cacheDir.mkdirs()
                val temp = File(cacheDir, "theta-learned-skill-${UUID.randomUUID()}.zip")
                try {
                    temp.writeBytes(zipBytes)
                    installSkillZip(temp)
                } finally {
                    runCatching { temp.delete() }
                }
                pluginId
            }
        }
    }
}
