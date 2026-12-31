package io.github.bytejuno.thetacore.agent.memory

import androidx.sqlite.SQLiteConnection
import io.github.bytejuno.thetacore.agent.ledger.execute
import java.security.MessageDigest
import java.util.Locale

internal const val MEMORY_SUPPRESSION_MS = 30L * 24 * 60 * 60 * 1000

internal fun createMemorySuppressionSchema(db: SQLiteConnection) {
    db.execute("""CREATE TABLE IF NOT EXISTS memory_suppression (
        fingerprint TEXT PRIMARY KEY NOT NULL, expires_at INTEGER NOT NULL) WITHOUT ROWID""")
    db.execute("CREATE INDEX IF NOT EXISTS memory_suppression_expiry ON memory_suppression(expires_at)")
}

private val whitespace = Regex("\\s+")
internal fun memoryFingerprint(text: String): String? {
    val normalized = MemoryStore.normalize(text).lowercase(Locale.ROOT).replace(whitespace, " ")
    if (normalized.isEmpty()) return null
    val input = "theta-memory-forgetting-v1\u0000$normalized".toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(input).joinToString("") { "%02x".format(it) }
}

/** Literal case-insensitive matching. No ranking or inference is used to select records for removal. */
data class MemoryForgetPlan internal constructor(
    val query: String,
    val includePreferences: Boolean,
    val entries: List<MemoryEntry>,
    val blocks: List<MemoryBlockRemoval>,
    val history: List<MemoryBlockHistory> = emptyList(),
)

data class MemoryBlockRemoval internal constructor(val original: MemoryBlock, val lines: List<String>) {
    val contentAfterRemoval: String get() = original.content.lines().filterNot { it in lines }.joinToString("\n")
}
