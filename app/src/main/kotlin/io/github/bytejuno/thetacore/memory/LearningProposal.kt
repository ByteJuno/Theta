package io.github.bytejuno.thetacore.memory

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import io.github.bytejuno.thetacore.agent.memory.CORE_BLOCK_KEYS
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID

internal const val MAX_LEARNING_PROPOSALS = 200
internal const val MAX_PROPOSAL_TITLE_CHARS = 120
internal const val MAX_PROPOSAL_RATIONALE_CHARS = 600
internal const val MAX_PROPOSAL_SKILL_MARKDOWN_CHARS = 32_000

internal enum class LearningProposalKind {
    MEMORY_ADD,
    MEMORY_UPDATE,
    MEMORY_DELETE,
    MEMORY_BLOCK,
    SKILL_CREATE,
}

internal enum class ProposalStatus {
    PENDING,
    APPROVED,
    REJECTED,
    FAILED,
}

internal data class LearningProposal(
    val id: String = UUID.randomUUID().toString(),
    val kind: LearningProposalKind,
    val title: String,
    val rationale: String = "",
    val content: String = "",
    val category: String = "general",
    val importance: Int = 3,
    val pinned: Boolean = false,
    val targetMemoryId: String? = null,
    val blockKey: String? = null,
    val skillSlug: String = "",
    val skillDescription: String = "",
    val skillMarkdown: String = "",
    val sourceSessionId: String? = null,
    val automatic: Boolean = false,
    val status: ProposalStatus = ProposalStatus.PENDING,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val appliedRef: String? = null,
    val errorMessage: String? = null,
) {
    init {
        UUID.fromString(id)
        require(title.isNotBlank() && title.length <= MAX_PROPOSAL_TITLE_CHARS) { "Invalid proposal title" }
        require(rationale.length <= MAX_PROPOSAL_RATIONALE_CHARS) { "Invalid proposal rationale" }
        require(content.length <= 2000) { "Invalid proposal content" }
        require(category.isNotBlank() && category.length <= 64 && category.none { it.isISOControl() }) { "Invalid category" }
        require(importance in 1..5) { "Invalid importance" }
        require(blockKey == null || blockKey in CORE_BLOCK_KEYS) { "Invalid blockKey" }
        require(skillDescription.length <= 240) { "Invalid skillDescription" }
        require(skillMarkdown.length <= MAX_PROPOSAL_SKILL_MARKDOWN_CHARS) { "Invalid skillMarkdown" }
        when (kind) {
            LearningProposalKind.MEMORY_ADD -> require(content.isNotBlank()) { "MEMORY_ADD requires content" }
            LearningProposalKind.MEMORY_UPDATE -> {
                require(!targetMemoryId.isNullOrBlank() && content.isNotBlank()) { "MEMORY_UPDATE requires targetMemoryId and content" }
            }
            LearningProposalKind.MEMORY_DELETE -> {
                require(!targetMemoryId.isNullOrBlank()) { "MEMORY_DELETE requires targetMemoryId" }
            }
            LearningProposalKind.MEMORY_BLOCK -> {
                require(blockKey in CORE_BLOCK_KEYS && content.length <= 1200) { "MEMORY_BLOCK requires valid blockKey" }
            }
            LearningProposalKind.SKILL_CREATE -> {
                require(skillSlug.isNotBlank() && skillMarkdown.isNotBlank()) { "SKILL_CREATE requires skillSlug and skillMarkdown" }
            }
        }
    }

    fun duplicateKey(): String = when (kind) {
        LearningProposalKind.MEMORY_ADD -> "add:${category.lowercase(Locale.ROOT)}:${content.trim().lowercase(Locale.ROOT)}"
        LearningProposalKind.MEMORY_UPDATE -> "upd:${targetMemoryId.orEmpty()}"
        LearningProposalKind.MEMORY_DELETE -> "del:${targetMemoryId.orEmpty()}"
        LearningProposalKind.MEMORY_BLOCK -> "blk:${blockKey.orEmpty()}"
        LearningProposalKind.SKILL_CREATE -> "skl:${skillSlug.lowercase(Locale.ROOT)}"
    }
}

internal data class LearningProposalBook(
    val proposals: List<LearningProposal> = emptyList(),
    val requireApprovalForAutoExtract: Boolean = false,
    val recovered: Boolean = false,
) {
    val pendingCount: Int get() = proposals.count { it.status == ProposalStatus.PENDING }
}

/** One DataStore per no-backup file. Corruption fails closed to an empty, visibly recovered book. */
internal class LearningProposalStore(directory: File) {
    private val file = File(directory, "learning-proposals.json").canonicalFile
    private val store = synchronized(stores) {
        stores.getOrPut(file.path) {
            DataStoreFactory.create(
                storage = OkioStorage(FileSystem.SYSTEM, LearningProposalOkioSerializer, producePath = { file.toOkioPath() }),
                corruptionHandler = ReplaceFileCorruptionHandler { LearningProposalBook(recovered = true) },
            )
        }
    }

    val data get() = store.data
    suspend fun read(): LearningProposalBook = data.first()

    suspend fun setRequireApprovalForAutoExtract(required: Boolean) {
        store.updateData { it.copy(requireApprovalForAutoExtract = required) }
    }

    /** Enqueues a new pending proposal, updating any identical pending proposal instead of duplicating. */
    suspend fun enqueue(proposal: LearningProposal): LearningProposal {
        var stored = proposal
        store.updateData { book ->
            val key = proposal.duplicateKey()
            val existing = book.proposals.firstOrNull {
                it.status == ProposalStatus.PENDING && it.duplicateKey() == key
            }
            val updatedList = if (existing != null) {
                stored = proposal.copy(id = existing.id, createdAt = existing.createdAt, updatedAt = proposal.updatedAt)
                book.proposals.map { if (it.id == existing.id) stored else it }
            } else {
                listOf(proposal) + book.proposals
            }
            book.copy(proposals = trimBook(updatedList))
        }
        return stored
    }

    suspend fun updateProposal(id: String, transform: (LearningProposal) -> LearningProposal): LearningProposal? {
        var result: LearningProposal? = null
        store.updateData { book ->
            val next = book.proposals.map { item ->
                if (item.id == id) transform(item).also { result = it } else item
            }
            book.copy(proposals = trimBook(next))
        }
        return result
    }

    suspend fun clearResolved(): Int {
        var removed = 0
        store.updateData { book ->
            val kept = book.proposals.filter { it.status == ProposalStatus.PENDING || it.status == ProposalStatus.FAILED }
            removed = book.proposals.size - kept.size
            book.copy(proposals = kept)
        }
        return removed
    }

    suspend fun delete(id: String): Boolean {
        var removed = false
        store.updateData { book ->
            val kept = book.proposals.filterNot { it.id == id }
            removed = kept.size != book.proposals.size
            book.copy(proposals = kept)
        }
        return removed
    }

    private fun trimBook(list: List<LearningProposal>): List<LearningProposal> {
        if (list.size <= MAX_LEARNING_PROPOSALS) return list
        val active = list.filter { it.status == ProposalStatus.PENDING || it.status == ProposalStatus.FAILED }
        val resolved = list.filterNot { it.status == ProposalStatus.PENDING || it.status == ProposalStatus.FAILED }
        val remainingSlots = (MAX_LEARNING_PROPOSALS - active.size).coerceAtLeast(0)
        return (active.take(MAX_LEARNING_PROPOSALS) + resolved.take(remainingSlots))
            .sortedByDescending { it.updatedAt }
    }

    companion object {
        private val stores = mutableMapOf<String, DataStore<LearningProposalBook>>()
    }
}

private object LearningProposalOkioSerializer : OkioSerializer<LearningProposalBook> {
    override val defaultValue = LearningProposalBook()
    override suspend fun readFrom(source: BufferedSource) = LearningProposalSerializer.readFrom(source.inputStream())
    override suspend fun writeTo(t: LearningProposalBook, sink: BufferedSink) = LearningProposalSerializer.writeTo(t, sink.outputStream())
}

internal object LearningProposalSerializer : Serializer<LearningProposalBook> {
    private const val MAX_BYTES = 2_000_000
    override val defaultValue = LearningProposalBook()

    override suspend fun readFrom(input: InputStream): LearningProposalBook {
        val bytes = input.readNBytes(MAX_BYTES + 1)
        try {
            require(bytes.size <= MAX_BYTES)
            val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            require(root.getValue("version").jsonPrimitive.int == 1)
            val requireApproval = root["requireApprovalForAutoExtract"] == JsonPrimitive(true)
            val recovered = root["recovered"] == JsonPrimitive(true)
            val items = (root["proposals"] as? JsonArray).orEmpty().take(MAX_LEARNING_PROPOSALS).mapNotNull { el ->
                runCatching { decodeProposal(el.jsonObject) }.getOrNull()
            }
            return LearningProposalBook(items, requireApproval, recovered)
        } catch (error: Exception) {
            throw CorruptionException("Invalid learning proposals", error)
        }
    }

    private fun decodeProposal(o: JsonObject): LearningProposal {
        fun str(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun optInt(key: String) = (o[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        fun optLong(key: String) = (o[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val decodedTitle = requireNotNull(str("title"))
        return LearningProposal(
            id = requireNotNull(str("id")),
            kind = LearningProposalKind.valueOf(requireNotNull(str("kind"))),
            title = decodedTitle,
            rationale = str("rationale").orEmpty(),
            content = str("content").orEmpty(),
            category = str("category") ?: "general",
            importance = optInt("importance") ?: 3,
            pinned = o["pinned"] == JsonPrimitive(true),
            targetMemoryId = str("targetMemoryId"),
            blockKey = str("blockKey"),
            skillSlug = str("skillSlug").orEmpty(),
            skillDescription = str("skillDescription").orEmpty(),
            skillMarkdown = str("skillMarkdown").orEmpty(),
            sourceSessionId = str("sourceSessionId"),
            automatic = o["automatic"] == JsonPrimitive(true),
            status = str("status")?.let(ProposalStatus::valueOf) ?: ProposalStatus.PENDING,
            createdAt = optLong("createdAt") ?: 0L,
            updatedAt = optLong("updatedAt") ?: 0L,
            appliedRef = str("appliedRef"),
            errorMessage = str("errorMessage"),
        )
    }

    private fun encode(book: LearningProposalBook): ByteArray {
        val json = buildJsonObject {
            put("version", 1)
            if (book.requireApprovalForAutoExtract) put("requireApprovalForAutoExtract", true)
            if (book.recovered) put("recovered", true)
            putJsonArray("proposals") {
                book.proposals.take(MAX_LEARNING_PROPOSALS).forEach { p ->
                    addJsonObject {
                        put("id", p.id)
                        put("kind", p.kind.name)
                        put("title", p.title)
                        if (p.rationale.isNotEmpty()) put("rationale", p.rationale)
                        if (p.content.isNotEmpty()) put("content", p.content)
                        if (p.category != "general") put("category", p.category)
                        if (p.importance != 3) put("importance", p.importance)
                        if (p.pinned) put("pinned", true)
                        p.targetMemoryId?.let { put("targetMemoryId", it) }
                        p.blockKey?.let { put("blockKey", it) }
                        if (p.skillSlug.isNotEmpty()) put("skillSlug", p.skillSlug)
                        if (p.skillDescription.isNotEmpty()) put("skillDescription", p.skillDescription)
                        if (p.skillMarkdown.isNotEmpty()) put("skillMarkdown", p.skillMarkdown)
                        p.sourceSessionId?.let { put("sourceSessionId", it) }
                        if (p.automatic) put("automatic", true)
                        put("status", p.status.name)
                        put("createdAt", p.createdAt)
                        put("updatedAt", p.updatedAt)
                        p.appliedRef?.let { put("appliedRef", it) }
                        p.errorMessage?.let { put("errorMessage", it) }
                    }
                }
            }
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    override suspend fun writeTo(t: LearningProposalBook, output: OutputStream) {
        val bytes = encode(t)
        require(bytes.size <= MAX_BYTES)
        output.write(bytes)
    }
}
