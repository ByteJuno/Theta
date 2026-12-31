package io.github.bytejuno.thetacore.agent.memory

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.SqliteRunHistory
import org.junit.Test
import java.nio.file.Files
import kotlin.test.*

class MemoryStoreTest {
    private fun database() = AgentDatabase.open(Files.createTempDirectory("memories").resolve(AgentDatabase.FILE_NAME), BundledSQLiteDriver())

    @Test fun forgetMatchesAcrossMemoryVolumesAndSuppressesRecreationForThirtyDays() = database().use { db ->
        var now = 1L
        val store = MemoryStore(db) { now }
        val removed = store.save("Client Orchid agreed", archived = true)
        val expired = store.save("Old calendar for Orchid", expiresAt = 1L)
        val kept = store.save("Tulip launch")
        val before = store.saveBlock("active_context", "- Orchid delivery\n- Tulip delivery")
        store.saveBlock("preferences", "Use Orchid labels")
        val plan = store.previewForget("orchid", includePreferences = false)
        assertEquals(setOf(removed.id, expired.id), plan.entries.map { it.id }.toSet())
        assertEquals(listOf("- Orchid delivery"), plan.blocks.single().lines)
        assertTrue(store.forget(plan, listOf("An Orchid briefing excerpt")))
        assertNull(store.get(removed.id))
        assertNull(store.get(expired.id))
        assertEquals(kept, store.get(kept.id))
        assertEquals("- Tulip delivery", store.getBlock("active_context")?.content)
        assertEquals("Use Orchid labels", store.getBlock("preferences")?.content)
        assertFalse(store.restoreEntry(null, removed))
        assertFalse(store.restoreBlock("active_context", store.getBlock("active_context"), before))
        assertTrue(MemoryStore(db) { now }.suppresses("Other text\nCLIENT  ORCHID agreed"))
        assertTrue(store.suppresses("AN ORCHID BRIEFING EXCERPT"))
        assertNull(store.writeExtracted("Client Orchid agreed") { fail("Forgotten automation must not run") })
        assertFalse(store.suppresses("Client Orchid tentatively agreed"))
        now += MEMORY_SUPPRESSION_MS
        assertFalse(store.suppresses("Orchid"))
        assertEquals("saved", store.writeExtracted("Client Orchid agreed") { "saved" })
        val second = store.previewForget("Orchid", includePreferences = true)
        assertTrue(store.forget(second))
        assertNull(store.getBlock("preferences"))
    }

    @Test fun forgetRequiresReviewOfNewMatchesAndMigratesVersion26() {
        val file = Files.createTempDirectory("memory-v26").resolve(AgentDatabase.FILE_NAME)
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            MemoryStore(db).save("Orchid remains")
            db.connection.execute("DROP TABLE memory_suppression")
            db.connection.execute("PRAGMA user_version=26")
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = MemoryStore(db)
            val initial = store.previewForget("Orchid", false)
            assertEquals("Orchid remains", initial.entries.single().content)
            store.save("Orchid again")
            assertFalse(store.forget(initial))
            assertFalse(store.suppresses("Orchid"))
            assertEquals(2, store.previewForget("Orchid", false).entries.size)
            assertTrue(store.forget(store.previewForget("Orchid", false)))
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = MemoryStore(db)
            assertTrue(store.suppresses("Orchid remains"))
            assertTrue(store.search().isEmpty())
        }
    }

    @Test fun versionEightUpgradeKeepsHistoryLedgerAndBlobBytes() {
        val file = Files.createTempDirectory("memory-upgrade").resolve(AgentDatabase.FILE_NAME)
        var records = emptyList<InvocationRecord>()
        var blob: io.github.bytejuno.thetacore.agent.ledger.BlobRef? = null
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "old-session").use {
                it.append(0, listOf(message(Role.USER, textPart("history survives"))))
                blob = SessionDocumentBlobs(db).put("old-session", "document survives")
            }
            SqliteInvocationStore.open(db).use { store ->
                val ledger = InvocationLedger(store, DefinitionGate(), ArgumentsValidator { _, _ -> true })
                ledger.recoverColdStart("before")
                val input = InvocationInput(BindingValue.copyOf(callBinding("p", "r", null, 0, "w")),
                    "chain", "old-session", "run", "step", 0, "{}", null, false, Risk.READ, true, "tool")
                assertIs<Mutation.Applied>(ledger.recordInvocation(input)); records = store.records()
            }
            db.connection.execute("DROP TABLE shared_import_receipts")
            db.connection.execute("DROP TABLE memories"); db.connection.execute("DROP TABLE memory_settings")
            db.connection.execute("DROP TABLE sdk_blobs"); db.connection.execute("PRAGMA user_version=8")
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            assertEquals(AgentDatabase.SCHEMA_VERSION.toLong(), db.connection.longValue("PRAGMA user_version"))
            assertEquals("wal", db.connection.textValue("PRAGMA journal_mode"))
            assertEquals(2L, db.connection.longValue("PRAGMA synchronous"))
            SqliteInvocationStore.open(db).use { assertEquals(records, it.records()) }
            SqliteRunHistory.open(db, "old-session").use { assertEquals(1L, it.revision())
                assertEquals("history survives", (it.snapshot().messages.single().parts.single() as ContentPart.Text).text) }
            assertEquals("document survives", SessionDocumentBlobs(db).read("old-session", blob!!.id, 0)!!.second.toString(Charsets.UTF_8))
            MemoryStore(db).save("prefers Chinese", sourceSessionId = "old-session")
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            assertEquals("prefers Chinese", MemoryStore(db).search().single().content)
        }
    }

    @Test fun versionFourteenUpgradePreservesFactsAndSettings() {
        val file = Files.createTempDirectory("memory-v14").resolve(AgentDatabase.FILE_NAME)
        var id = ""
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = MemoryStore(db); id = store.save("legacy fact", "preferences", true, "source").id; store.setEnabled(false)
            db.connection.execute("ALTER TABLE memories RENAME TO memory_v15_fixture")
            db.connection.execute("""CREATE TABLE memories (id TEXT PRIMARY KEY NOT NULL,category TEXT NOT NULL,content TEXT NOT NULL,
                pinned INTEGER NOT NULL CHECK(pinned IN (0,1)),created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,source_session_id TEXT,UNIQUE(category,content))""")
            db.connection.execute("INSERT INTO memories SELECT id,category,content,pinned,created_at,updated_at,source_session_id FROM memory_v15_fixture")
            db.connection.execute("DROP TABLE memory_v15_fixture")
            db.connection.execute("CREATE INDEX memory_recency ON memories(pinned DESC,updated_at DESC,id)")
            db.connection.execute("DROP TABLE memory_settings")
            db.connection.execute("CREATE TABLE memory_settings (id INTEGER PRIMARY KEY CHECK(id=1),enabled INTEGER NOT NULL CHECK(enabled IN (0,1)))")
            db.connection.execute("INSERT INTO memory_settings VALUES(1,0)")
            db.connection.execute("DROP TABLE memory_blocks"); db.connection.execute("DROP TABLE memory_extraction_cursors")
            db.connection.execute("PRAGMA user_version=14")
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = MemoryStore(db); val entry = store.get(id)!!
            assertEquals(AgentDatabase.SCHEMA_VERSION.toLong(), db.connection.longValue("PRAGMA user_version")); assertFalse(store.enabled())
            assertEquals("legacy fact", entry.content); assertEquals("source", entry.sourceSessionId); assertTrue(entry.pinned)
            assertEquals(3, entry.importance); assertEquals(0L, entry.accessCount); assertNull(entry.expiresAt); assertFalse(entry.archived)
            assertTrue(store.autoExtractEnabled()); assertEquals(0, store.extractionCursor("source"))
            store.saveBlock("user_profile", "profile"); store.setExtractionCursor("source", 2)
        }
    }

    @Test fun blocksUpdatesExpiryArchiveAndUndoPreserveMetadata() = database().use { db ->
        var now = 100L; val store = MemoryStore(db) { now }
        val block = store.saveBlock("preferences", "  tea  ", sourceSessionId = "chat")
        assertEquals("tea", block.content); assertEquals(listOf(block), store.blocks())
        assertFailsWith<IllegalArgumentException> { store.saveBlock("other", "x") }
        assertFailsWith<IllegalArgumentException> { store.saveBlock("preferences", "x".repeat(1201)) }
        assertFailsWith<IllegalArgumentException> { store.saveBlock("preferences", "\uD800") }
        store.clearBlock("preferences"); assertNull(store.getBlock("preferences"))
        val first = store.save("fact", importance = 5, expiresAt = 200)
        store.recordAccess(listOf(first.id, first.id), 120)
        assertEquals(first.updatedAt, store.get(first.id)!!.updatedAt); assertEquals(1L, store.get(first.id)!!.accessCount)
        assertEquals(120L, store.get(first.id)!!.lastAccessedAt)
        now = 150
        val updated = store.update(first.id, content = "edited", importance = 2, pinned = true)
        assertEquals(200L, updated.expiresAt); assertEquals(first.createdAt, updated.createdAt)
        assertTrue(store.restoreEntry(updated, first)); assertEquals(first, store.get(first.id))
        store.archive(first.id); assertTrue(store.search().isEmpty()); assertEquals(0, store.usage().count)
        store.unarchive(first.id); assertEquals(1, store.usage().count)
        now = 200
        assertTrue(store.search().isEmpty()); assertTrue(store.rankForQuery("fact").isEmpty()); assertTrue(store.promptEntries().isEmpty())
        assertEquals(0, store.usage().count); assertEquals(1, store.pruneExpired()); assertNull(store.get(first.id))
        val noExpiry = store.save("forever", expiresAt = 250)
        assertNull(store.update(noExpiry.id, clearExpiry = true).expiresAt)
        assertFailsWith<IllegalArgumentException> { store.update(noExpiry.id, importance = 6) }
        db.ready()
    }

    @Test fun portableRankerSupportsCjkLatinAndStableBoosts() {
        assertEquals(listOf("中", "文", "中文", "茶", "文茶", "café", "123"), MemoryRanker.tokenize("中文茶 CAFÉ 123"))
        val old = MemoryEntry("a", "general", "green tea", false, 0, 0, null)
        val recent = old.copy(id = "b", updatedAt = 2_592_000_000)
        val important = recent.copy(id = "c", importance = 5)
        val chinese = old.copy(id = "d", content = "喜欢中文和绿茶")
        assertEquals(listOf("c", "b", "a"), MemoryRanker.rank(listOf(old, recent, important), "green tea", 2_592_000_000).map { it.id })
        assertEquals(listOf(chinese), MemoryRanker.rank(listOf(old, chinese), "中文 绿茶", 100))
        assertTrue(MemoryRanker.rank(listOf(old.copy(archived = true), recent.copy(expiresAt = 100)), "tea", 100).isEmpty())
    }

    @Test fun tieredPromptEscapesWholeJsonAndKeepsSurrogatesWithinBudget() = database().use { db ->
        val store = MemoryStore(db)
        CORE_BLOCK_KEYS.forEach { store.saveBlock(it, "\"😀\n".repeat(250)) }
        store.save("Pinned fact", pinned = true, importance = 5)
        for (budget in listOf(0, 1, 150, 600, 4000)) {
            val snapshot = MemoryPrompt.tieredSnapshot(store.blocks(), store.promptEntries(), budget)
            assertTrue(snapshot.section.length <= budget)
            assertTrue(io.github.bytejuno.thetacore.agent.run.HistoryCodec.isUtf8(snapshot.section))
            if (snapshot.section.isNotEmpty()) {
                assertTrue(snapshot.section.endsWith("End remembered facts."))
                val lines = snapshot.section.lines().drop(1).dropLast(1)
                lines.forEach { kotlinx.serialization.json.Json.parseToJsonElement(it) }
                assertTrue(lines.filter { it.contains("\"block\"") }.sumOf { it.length + 1 } <= 1600)
            }
        }
        assertTrue(MemoryPrompt.tieredSection(store.blocks(), store.promptEntries()).contains("Pinned fact"))
    }

    @Test fun querySnapshotIncludesCorePinnedAndMatchingFactsOnlyWhenEnabled() = database().use { db ->
        val store = MemoryStore(db)
        store.saveBlock("preferences", "Uses Chinese")
        val pinned = store.save("Always relevant", pinned = true)
        val matching = store.save("Enjoys green tea")
        store.save("Owns a bicycle")
        val snapshot = store.promptSnapshot("green tea")
        assertEquals(setOf(pinned.id, matching.id), snapshot.entryIds.toSet())
        assertEquals(listOf(pinned.id, matching.id), snapshot.entries.map { it.id })
        assertEquals("Uses Chinese", snapshot.blocks.single().content)
        assertEquals(0L, store.get(matching.id)!!.accessCount)
        assertTrue(snapshot.section.contains("Uses Chinese")); assertFalse(snapshot.section.contains("bicycle"))
        store.recordAccess(snapshot.entryIds)
        assertEquals(matching.updatedAt, store.get(matching.id)!!.updatedAt)
        store.setEnabled(false)
        assertEquals(MemoryPrompt.TieredSnapshot("", emptyList()), store.promptSnapshot("tea"))
    }

    @Test fun bothPromptTiersShareOneExpiryBoundaryAndKeepCategoryProvenance() = database().use { db ->
        var now = 10L
        val store = MemoryStore(db) { now++ }
        val pinned = store.save("green tea", "preferences", pinned = true, expiresAt = 101)
        val other = store.save("green tea", "shopping", expiresAt = 101)
        store.save("green tea", "expired", expiresAt = 100)
        now = 100L
        val snapshot = store.promptSnapshot("green tea")
        assertEquals(101L, now)
        assertEquals(listOf(pinned.id, other.id), snapshot.entryIds)
        assertEquals(listOf("preferences", "shopping"), snapshot.entries.map { it.category })
        assertTrue(store.promptSnapshot("green tea").entries.isEmpty())
        assertFailsWith<IllegalArgumentException> { store.saveBlock("preferences", "bad\u0000input") }
        assertTrue(store.blocks().isEmpty())
    }

    @Test fun activeSqlPagesAndPromptSnapshotsMatchFullCorpusAcrossCutoffs() = database().use { db ->
        var now = 1L
        val store = MemoryStore(db) { now }
        val special = "项目'_%"
        val oldest = store.save("unique needle", special)
        val rows = listOf(oldest) + List(133) { i ->
            now = 2L + i / 4
            store.save("entry $i", if (i % 2 == 0) special else "General", pinned = i % 7 == 0,
                expiresAt = when (i % 11) { 0 -> 100L; 1 -> 101L; else -> null }, archived = i % 13 == 0)
        }
        now = 100L
        val active = rows.filter { it.active(now) }.sortedWith(compareByDescending<MemoryEntry> { it.pinned }
            .thenByDescending { it.updatedAt }.thenBy { it.id })
        assertTrue(active.indexOf(oldest) >= 100)
        for (category in listOf(null, special, "General", "general")) {
            val filtered = active.filter { category == null || it.category == category }
            for (offset in listOf(0, 17, 97, 100, 1000)) {
                assertEquals(filtered.drop(offset).take(23), store.search("  ", category, 23, offset))
            }
            assertEquals(filtered.take(19), store.rankForQuery("", 19, category = category))
            assertEquals(MemoryRanker.rank(filtered, "entry 8", now).take(19),
                store.rankForQuery("entry 8", 19, category = category))
        }
        assertEquals(active.take(100), store.promptEntries())
        assertEquals(MemoryPrompt.tieredSnapshot(emptyList(), active.take(100)), store.promptSnapshot("\n"))
        val ranked = active.take(100).filter { it.pinned } + MemoryRanker.rank(rows, "unique needle", now).take(30)
        assertEquals(MemoryPrompt.tieredSnapshot(emptyList(), ranked), store.promptSnapshot("unique needle"))
        assertEquals(listOf(oldest), store.search("unique needle", special, limit = 1))
        assertEquals(listOf(oldest), store.search("NEEDLE", special, limit = 1))
    }

    @Test fun sparseScoringMatchesFullTokenReferenceAcrossScriptsTiesAndLiteralFallback() {
        val entries = List(80) { i ->
            val content = listOf("Tea tea tea", "茶绿色茶", "café 12", "🙂", "東京かな", "한국어", "tea 中文", "🔎")
            MemoryEntry("id$i", if (i % 3 == 0) "tea" else "general", content[i % content.size], i % 11 == 0,
                0, (i % 4).toLong(), null, importance = 1 + i % 5, accessCount = (i % 7).toLong(),
                expiresAt = if (i % 13 == 0) 10 else null, archived = i % 17 == 0)
        }
        val active = entries.filter { it.active(10) }
        val docs = active.associateWith { MemoryRanker.tokenize(it.category + " " + it.content) }
        val average = docs.values.map { it.size }.average()
        for (query in listOf("茶 tea tea", "CAFÉ 12", "かな 한국어", "🙂", "nohit", "tea", "中文 tea", "ea", "茶".repeat(120))) {
            val terms = MemoryRanker.tokenize(query).distinct()
            val expected = active.mapNotNull { entry ->
                val tokens = docs.getValue(entry)
                val lexical = terms.sumOf { term ->
                    val count = tokens.count { it == term }
                    val df = docs.values.count { term in it }
                    kotlin.math.ln(1 + (active.size - df + 0.5) / (df + 0.5)) * count * 2.2 /
                        (count + 1.2 * (0.25 + 0.75 * tokens.size / average))
                }
                val literal = entry.content.contains(query, true) || entry.category.contains(query, true)
                if (!literal && lexical == 0.0) return@mapNotNull null
                val recency = kotlin.math.exp(-kotlin.math.ln(2.0) * (10.0 - entry.updatedAt) / 2_592_000_000.0)
                entry to (lexical + (if (literal) 1.0 else 0.0) + (if (entry.pinned) 1.5 else 0.0) +
                    0.25 * entry.importance + 0.5 * recency + 0.15 * kotlin.math.ln(1.0 + entry.accessCount))
            }.sortedWith(compareByDescending<Pair<MemoryEntry, Double>> { it.second }
                .thenByDescending { it.first.updatedAt }.thenBy { it.first.id }).map { it.first.id }
            assertEquals(expected, MemoryRanker.rank(entries, query, 10).map { it.id }, query)
        }
    }

    @Test fun editorRejectsConcurrentChangesAndKeepsTheLatestProvenance() = database().use { db ->
        val store = MemoryStore(db)
        assertTrue(store.editBlock("preferences", null, "hello"))
        store.saveBlock("preferences", "new", sourceSessionId = "updated")
        assertFalse(store.editBlock("preferences", "hello", "other"))
        assertFalse(store.editBlock("preferences", "hello", ""))
        assertEquals("new", store.getBlock("preferences")!!.content)
        assertTrue(store.editBlock("preferences", "new", "my draft"))
        assertEquals("updated", store.getBlock("preferences")!!.sourceSessionId)
        assertTrue(store.editBlock("preferences", "my draft", ""))
        assertNull(store.getBlock("preferences"))
        assertFalse(store.editBlock("preferences", "my draft", "restore deleted"))
    }

    @Test fun blockHistoryKeepsPreviousContentAndSkipsIdenticalWrites() = database().use { db ->
        var now = 10L
        val store = MemoryStore(db) { now++ }
        val first = store.saveBlock("preferences", "中文优先")
        assertTrue(store.blockHistory("preferences").isEmpty())
        val same = store.saveBlock("preferences", "中文优先")
        assertEquals(first, same)
        assertTrue(store.blockHistory("preferences").isEmpty())
        val second = store.saveBlock("preferences", "先给结论")
        val history = store.blockHistory("preferences")
        assertEquals(1, history.size)
        assertEquals(first.content, history.single().content)
        assertEquals(first.revision, history.single().revision)
        assertEquals(second.revision, first.revision + 1)
        assertTrue(history.single().byteSize > 0)
    }

    @Test fun blockHistoryKeepsTenNewestVersionsAndUsesSnapshotIdAsTieBreaker() = database().use { db ->
        val store = MemoryStore(db) { 100L }
        store.saveBlock("active_context", "version-0")
        repeat(11) { index -> store.saveBlock("active_context", "version-" + (index + 1)) }
        val history = store.blockHistory("active_context")
        assertEquals(MemoryStore.MAX_BLOCK_HISTORY_VERSIONS, history.size)
        assertEquals("version-10", history.first().content)
        assertEquals("version-1", history.last().content)
        assertTrue(history.zipWithNext().all { (a, b) -> a.snapshotId > b.snapshotId })
        val rows = db.connection.prepare("SELECT snapshot_id FROM memory_block_history WHERE block_key='active_context' ORDER BY revision DESC, snapshot_id DESC").use { cursor ->
            buildList { while (cursor.step()) add(cursor.getLong(0)) }
        }
        assertEquals(history.map { it.snapshotId }, rows)
    }

    @Test fun rollbackRequiresCurrentRevisionAndContinuesRevisionSequence() = database().use { db ->
        var now = 1L
        val store = MemoryStore(db) { now++ }
        val first = store.saveBlock("user_profile", "first")
        val second = store.saveBlock("user_profile", "second")
        val snapshot = store.blockHistory("user_profile").single()
        assertFalse(store.rollbackBlock("user_profile", snapshot.snapshotId, first.revision))
        assertEquals(second.content, store.getBlock("user_profile")!!.content)
        assertTrue(store.rollbackBlock("user_profile", snapshot.snapshotId, second.revision))
        val restored = store.getBlock("user_profile")!!
        assertEquals(first.content, restored.content)
        assertEquals(second.revision + 1, restored.revision)
        assertEquals(2, store.blockHistory("user_profile").size)
    }

    @Test fun clearAndForgetRemoveBlockHistory() = database().use { db ->
        val store = MemoryStore(db)
        store.saveBlock("active_context", "remove this later")
        store.saveBlock("active_context", "keep this")
        assertTrue(store.blockHistory("active_context").isNotEmpty())
        val plan = store.previewForget("remove this", includePreferences = true)
        assertEquals(1, plan.history.size)
        assertTrue(store.forget(plan))
        assertTrue(store.blockHistory("active_context").isEmpty())
        store.saveBlock("active_context", "one")
        store.saveBlock("active_context", "two")
        store.clearBlock("active_context")
        assertTrue(store.blockHistory("active_context").isEmpty())
        assertEquals(AgentDatabase.SCHEMA_VERSION.toLong(), db.connection.longValue("PRAGMA user_version"))
        assertEquals(1L, db.connection.longValue("SELECT count(*) FROM sqlite_master WHERE name='memory_block_history'"))
    }

    @Test fun upgradeFromVersion28PreservesProfileAndSupportsRollbackAfterReopen() {
        val file = Files.createTempDirectory("memory-v28").resolve(AgentDatabase.FILE_NAME)
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            MemoryStore(db).saveBlock("user_profile", "升级前", sourceSessionId = "original")
            db.connection.execute("DROP TABLE memory_block_history")
            db.connection.execute("ALTER TABLE memory_blocks DROP COLUMN revision")
            db.connection.execute("PRAGMA user_version=28")
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = MemoryStore(db)
            assertEquals("升级前", store.getBlock("user_profile")?.content)
            assertTrue(store.blockHistory("user_profile").isEmpty())
            store.saveBlock("user_profile", "升级后", sourceSessionId = "changed")
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = MemoryStore(db)
            val old = store.blockHistory("user_profile").single()
            assertEquals(1L, old.revision)
            assertTrue(store.rollbackBlock("user_profile", old.snapshotId, 2L))
            val restored = store.getBlock("user_profile")!!
            assertEquals("升级前", restored.content)
            assertEquals("original", restored.sourceSessionId)
            assertEquals(3L, restored.revision)
            assertEquals("升级后", store.blockHistory("user_profile").first().content)
        }
    }

    @Test fun forgettingEveryCurrentLinePreservesUnmatchedHistoryAndSuppressesOnlyMatchingLines() = database().use { db ->
        val store = MemoryStore(db)
        val key = "user_profile"
        store.saveBlock(key, "keep old")
        val mixed = store.saveBlock(key, "keep this\nOrchid notes")
        store.saveBlock(key, "Orchid today")
        val plan = store.previewForget("orchid", false)
        assertEquals(mixed.content, plan.history.single().content)
        assertTrue(store.forget(plan))
        val blank = store.getBlock(key)!!
        assertEquals("", blank.content)
        assertFalse(store.suppresses("keep this"))
        assertFalse(store.suppresses(key))
        assertTrue(store.suppresses("Orchid notes"))
        assertFalse(store.restoreBlock(key, blank, mixed))
        assertFalse(store.rollbackBlock(key, plan.history.single().snapshotId, blank.revision))
        val remaining = store.blockHistory(key).single()
        assertEquals("keep old", remaining.content)
        assertTrue(store.rollbackBlock(key, remaining.snapshotId, blank.revision))
        assertEquals("keep old", store.getBlock(key)?.content)
        store.clear()
        assertTrue(store.blockHistory(key).isEmpty())
    }

    @Test fun undoCreatesANewRevisionAndInvalidatesOpenHistoryAndForgetPlans() = database().use { db ->
        val store = MemoryStore(db) { 10L }
        val key = "user_profile"
        val first = store.saveBlock(key, "Orchid")
        val second = store.saveBlock(key, "Iris")
        val plan = store.previewForget("orchid", false)
        assertTrue(store.restoreBlock(key, second, first))
        assertEquals(second.revision + 1, store.getBlock(key)?.revision)
        assertEquals(second.content, store.blockHistory(key).first().content)
        assertFalse(store.rollbackBlock(key, plan.history.single().snapshotId, second.revision))
        assertFalse(store.forget(plan))
        assertFalse(store.suppresses(first.content))
    }

    @Test fun previewUsesExactlyTheLongestPrefixThatFitsIncludingEscaping() {
        val source = "茶😀\"\n".repeat(200)
        val block = MemoryBlock("preferences", "prefs", source, 10)
        val snapshot = MemoryPrompt.tieredSnapshot(listOf(block), emptyList(), 480)
        val visible = snapshot.blocks.single().content
        assertEquals(setOf(block.key), snapshot.shortenedBlockKeys)
        assertTrue(MemoryPrompt.tieredSnapshot(snapshot.blocks, emptyList(), 480).shortenedBlockKeys.isEmpty())
        assertTrue(source.startsWith(visible) && visible.length < source.length)
        assertTrue(io.github.bytejuno.thetacore.agent.run.HistoryCodec.isUtf8(visible))
        assertEquals(snapshot.section, MemoryPrompt.tieredSection(snapshot.blocks, emptyList()))
        val longer = source.substring(0, source.offsetByCodePoints(visible.length, 1))
        assertTrue(MemoryPrompt.tieredSection(listOf(block.copy(content = longer)), emptyList()).length > 480)
    }

    @Test fun previewCountsOnlyUniqueBudgetMissesAndKeepsLaterShortFacts() {
        val large = MemoryEntry("big", "work", "hidden".repeat(100), true, 0, 0, null)
        val short = large.copy(id = "small", content = "kept", pinned = false)
        val entries = listOf(large, short, large, short)
        val snapshot = MemoryPrompt.tieredSnapshot(emptyList(), entries, 240)
        assertEquals(1, snapshot.skippedEntryCount)
        assertEquals(listOf(short.id), snapshot.entryIds)
        assertEquals(listOf(short), snapshot.entries)
        assertEquals(MemoryPrompt.tieredSection(emptyList(), listOf(short)), snapshot.section)
        assertFalse(snapshot.toString().contains("hidden"))
        assertEquals(2, MemoryPrompt.tieredSnapshot(emptyList(), entries, 0).skippedEntryCount)
        assertEquals(0, MemoryPrompt.tieredSnapshot(emptyList(), entries).skippedEntryCount)
    }

    @Test fun recentExtractionSessionsUseActivityAcrossEntireIndexAndSkipDeleted() = database().use { db ->
        repeat(55) { index ->
            SqliteRunHistory.create(db, "session-" + index.toString().padStart(2, '0')).use {
                it.append(0, listOf(message(Role.USER, textPart("hello"))))
            }
        }
        db.connection.execute("UPDATE sessions SET updated_at=1")
        db.connection.execute("UPDATE sessions SET updated_at=100 WHERE session_id='session-00'")
        db.connection.execute("UPDATE sessions SET updated_at=200 WHERE session_id='session-01'")
        db.connection.execute("INSERT INTO deleted_sessions VALUES('session-01')")
        assertEquals("session-00", db.recentSessionPreviews(1).single().sessionId)
        assertFalse(db.recentSessionPreviews(100).any { it.sessionId == "session-01" })
    }

    @Test fun crudDedupLiteralSearchPagingAndRecency() = database().use { db ->
        var time = 100L
        val memories = MemoryStore(db) { time++ }
        val first = memories.save("  cafe\u0301  ", "preferences", true, "first")
        val repeated = memories.save("café", "preferences", sourceSessionId = "second")
        assertEquals(first.id, repeated.id); assertEquals(first.createdAt, repeated.createdAt)
        assertTrue(repeated.pinned); assertTrue(repeated.updatedAt > first.updatedAt)
        assertEquals("second", repeated.sourceSessionId); assertEquals(1, memories.usage().count)
        val literal = memories.save("100%_中文", "device")
        assertEquals(listOf(literal), memories.search("%_"))
        assertEquals(listOf(literal), memories.search("中文", "device"))
        assertTrue(memories.search("中文", "other").isEmpty())
        assertEquals(first.id, memories.search(limit = 1).single().id)
        assertEquals(literal.id, memories.search(limit = 1, offset = 1).single().id)
        memories.pin(first.id, false)
        assertFalse(memories.get(first.id)!!.pinned)
        val edited = memories.save("tea", "preferences", false, id = first.id)
        assertEquals("second", edited.sourceSessionId)
        assertFailsWith<IllegalArgumentException> { memories.save("100%_中文", "device", id = first.id) }
        assertTrue(memories.delete(literal.id)); assertFalse(memories.delete(literal.id))
        memories.clear(); assertEquals(MemoryUsage(0, 0), memories.usage())
        db.ready()
    }

    @Test fun originalUnicodeAndLineEndingInputStillFindsNormalizedFacts() = database().use { db ->
        val store = MemoryStore(db)
        val original = "cafe\u0301\r\nau lait"
        val originalCategory = "the\u0301"
        val entry = store.save(original, originalCategory)
        assertEquals(listOf(entry), store.search(original))
        assertEquals(listOf(entry), store.search("cafe\u0301"))
        assertEquals(listOf(entry), store.search("café"))
        assertEquals(listOf(entry), store.search(originalCategory))
        assertEquals(listOf(entry), store.search(original, originalCategory))
    }

    @Test fun usageCountsUtf8AndKeepsInactiveDuplicatesOutOfActiveTotals() = database().use { db ->
        var now = 10L
        val store = MemoryStore(db) { now }
        val a = store.save("cafe\u0301😀", "Work", sourceSessionId = "会话😀")
        val b = store.save("备注", "work")
        val c = store.save("second", "Work", expiresAt = 20L)
        val archived = store.save("old", "资料", archived = true, expiresAt = 20L)
        fun expected(vararg entries: MemoryEntry) = MemoryUsage(entries.size, entries.sumOf {
            (it.category + it.content + it.sourceSessionId.orEmpty()).toByteArray(Charsets.UTF_8).size.toLong()
        })
        assertEquals(expected(a, b, c), store.usage())
        assertEquals(listOf("Work", "work"), store.categories())
        assertEquals(a, store.findDuplicate(" cafe\u0301😀 ", "Work"))
        assertNull(store.findDuplicate("\ud800"))
        assertNull(store.findDuplicate("old\u0000", "资料"))
        now = 20L
        assertEquals(expected(a, b), store.usage())
        assertEquals(archived, store.findDuplicate("old", "资料"))
        assertEquals(c, store.findDuplicate("second", "Work"))
        assertFailsWith<IllegalArgumentException> { store.update(a.id, content = "second") }
        assertFailsWith<IllegalArgumentException> { store.update(b.id, content = "old", category = "资料") }
        assertEquals(2, store.pruneExpired())
        assertEquals(0, store.pruneExpired())
        assertNull(store.findDuplicate("old", "资料"))
        val edited = store.update(a.id, content = "second")
        assertEquals(expected(edited, b), store.usage())
        assertTrue(store.restoreEntry(edited, a))
        assertEquals(expected(a, b), store.usage())
        store.archive(a.id)
        assertEquals(expected(b), store.usage())
        assertEquals(listOf("work"), store.categories())
        db.ready()
    }

    @Test fun invalidAndCountCapacityRejectionsNeverPoisonSharedDatabase() = database().use { db ->
        val store = MemoryStore(db)
        for (text in listOf("", " ", "x".repeat(2001), "\uD800", "x\u0000y"))
            assertFailsWith<IllegalArgumentException> { store.save(text) }
        assertFailsWith<IllegalArgumentException> { store.save("ok", "\n") }
        assertFailsWith<IllegalArgumentException> { store.search(limit = 101) }
        assertFailsWith<IllegalArgumentException> { store.search("x".repeat(201)) }
        repeat(MemoryStore.MAX_ENTRIES) { store.save("fact-$it") }
        assertFailsWith<MemoryCapacityException> { store.save("overflow") }
        store.save("fact-0", pinned = true) // Dedup remains possible at capacity.
        store.delete(store.search(limit = 1).single().id)
        store.save("replacement")
        SqliteRunHistory.create(db, "unaffected").use { it.append(0, listOf(message(Role.USER, textPart("still writable")))) }
    }

    @Test fun byteCapacityRejectsUpdateAtomicallyAndRecoversAfterDeletion() = database().use { db ->
        val store = MemoryStore(db)
        var full = false
        for (i in 0..200) {
            try { store.save("中".repeat(1990) + i) }
            catch (_: MemoryCapacityException) { full = true; break }
        }
        assertTrue(full); assertTrue(store.usage().bytes <= MemoryStore.MAX_TOTAL_BYTES)
        assertTrue(store.usage().count < MemoryStore.MAX_ENTRIES)
        store.clear(); store.save("healthy")
        assertEquals(1, store.usage().count); db.ready()
    }

    @Test fun disabledSurvivesReopenAndStillAllowsExplicitManagement() {
        val file = Files.createTempDirectory("memory-toggle").resolve(AgentDatabase.FILE_NAME)
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = MemoryStore(db); store.save("retained"); store.setEnabled(false)
            assertTrue(store.promptEntries().isEmpty())
            assertFailsWith<MemoryDisabledException> { store.save("model-write", requireEnabled = true) }
            assertFailsWith<MemoryDisabledException> { store.search(requireEnabled = true) }
            assertFailsWith<MemoryDisabledException> { store.delete(store.search().single().id, requireEnabled = true) }
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = MemoryStore(db); assertFalse(store.enabled()); assertEquals(1, store.search().size)
            store.save("manual edit"); store.setEnabled(true); assertEquals(2, store.promptEntries().size)
        }
    }

    @Test fun promptBudgetIncludesEscapingAndNeverMutatesOriginalPrompts() = database().use { db ->
        val store = MemoryStore(db)
        store.save("Pinned fact", pinned = true)
        repeat(10) { store.save("\"\n😀".repeat(300) + it) }
        val section = MemoryPrompt.section(store.promptEntries())
        assertTrue(section.length <= MemoryPrompt.MAX_CHARS)
        assertTrue(section.contains("Pinned fact"))
        assertEquals("", MemoryPrompt.section(store.promptEntries(), 1))
        assertEquals("base\n\n$section", MemoryPrompt.append("base", section))
        store.setEnabled(false)
        assertEquals("base", MemoryPrompt.append("base", MemoryPrompt.section(store.promptEntries())))
    }
}
