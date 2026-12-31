package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.run.*
import io.github.bytejuno.thetacore.agent.memory.MemoryStore
import org.junit.Test
import java.nio.file.Files
import kotlin.test.*

class SessionMetadataStoreTest {
    @Test fun failedOpeningRevokesOnlyTheUnpublishedComposerEvenWithAnotherChatRunning() = kotlinx.coroutines.runBlocking {
        AgentDatabase.open(file(), BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            val drafts = SessionComposerStore(db)
            SqliteRunHistory.create(db, "existing").use { existing ->
                metadata.selectChat(existing.sessionId)
                existing.beginRun()
                try {
                    for (quick in listOf(false, true)) {
                        lateinit var allocated: String
                        val failure = kotlinx.coroutines.CancellationException("cancel opening")
                        assertSame(failure, assertFailsWith<kotlinx.coroutines.CancellationException> {
                            metadata.openNewComposer(quick) { id ->
                                allocated = id
                                SqliteRunHistory.open(db, id).use {
                                    assertTrue(metadata.isDraft(id))
                                    assertEquals(quick, metadata.isQuickDraft(id))
                                    throw failure
                                }
                            }
                        })
                        assertFalse(metadata.isDraft(allocated))
                        assertFalse(db.isSessionDeleted(allocated))
                        drafts.save(allocated, ComposerSnapshot("late", "late picker", emptyList()), emptyList())
                        assertFalse(metadata.hasSession(allocated))
                        assertEquals(existing.sessionId, metadata.selectedChat())
                        assertEquals(listOf(existing.sessionId), db.sessionIds())
                    }
                } finally { existing.endRun() }
            }
        }
    }

    @Test fun failedOpeningPreservesMaterializedAttachmentsSelectionsAndOutstandingOwners() = kotlinx.coroutines.runBlocking {
        AgentDatabase.open(file(), BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            val drafts = SessionComposerStore(db)
            suspend fun retained(action: (String) -> Unit): String {
                lateinit var allocated: String
                assertFailsWith<IllegalStateException> {
                    metadata.openNewComposer(quick = false) { id ->
                        allocated = id
                        action(id)
                        error("failed after handoff")
                    }
                }
                assertTrue(metadata.isDraft(allocated))
                return allocated
            }
            val image = ComposerImage("photo", "image/png", byteArrayOf(1, 2, 3))
            val saved = retained { drafts.save(it, ComposerSnapshot("v", "", listOf(image)), emptyList()) }
            assertContentEquals(image.bytes, drafts.read(saved).images.single().bytes)
            assertTrue(metadata.hasSession(saved))
            assertFalse(metadata.isVisibleChat(saved))
            val selected = retained(metadata::selectChat)
            assertFalse(metadata.hasSession(selected))
            lateinit var handle: SqliteRunHistory
            retained { handle = SqliteRunHistory.open(db, it) }
            handle.close()
            lateinit var pending: java.io.Closeable
            retained { pending = drafts.reserveSubmission(it, ComposerConsumption(setOf("pending"), emptySet())) }
            pending.close()
            val opened = metadata.openNewComposer(quick = true) {}
            assertTrue(metadata.isQuickDraft(opened))
            assertTrue(db.sessionIds().isEmpty())
        }
    }

    @Test fun taskArchiveMigratesLegacyChatsPaginatesAndOnlyPromotesAnExplicitSelection() {
        val path = file()
        val id = java.util.UUID.randomUUID().toString()
        val other = java.util.UUID.randomUUID().toString()
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "original").close()
            SessionMetadataStore(db).selectChat("original")
            db.transaction {
                db.connection.execute("DROP TABLE task_archives")
                db.connection.execute("PRAGMA user_version=21")
            }
        }
        val saved = AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            val archive = metadata.taskArchives
            val key = TaskArchiveKey(id, "River", 1100, true)
            fun add(k: TaskArchiveKey, text: String) = archive.create(k).use {
                it.append(0, listOf(message(Role.USER, textPart(text))))
                archive.record(it.sessionId, text)
                it.sessionId
            }
            val older = add(key, "bridge")
            val newer = add(key.copy(name = "River report"), "north bank")
            add(key.copy(taskId = other, channel = false), "private")
            assertEquals("original", metadata.selectedChat())
            assertEquals(listOf("original"), db.sessionIds())
            assertEquals(listOf("original"), metadata.page().sessions.map { it.sessionId })
            assertFalse(metadata.isVisibleChat(older))
            assertNull(metadata.latestMessageMatch(older, "bridge", SessionGroupFilter.All))
            assertEquals(listOf(TaskChannelPreview(id, "River report", 2, 1100, null, "north bank")), archive.channels())
            val page = archive.page(id, true, limit = 1)
            assertEquals(newer, page.items.single().sessionId)
            assertEquals(newer, archive.page(query = "bank RIVER").items.single().sessionId)
            add(key.copy(channel = false), "another")
            assertEquals(older, archive.page(id, before = assertNotNull(page.next)).items.single().sessionId)
            assertEquals(4, archive.page().items.size)
            assertEquals(2, archive.page(id, channelOnly = true).items.size)
            // Selecting an archived run previews it without polluting the regular session list.
            metadata.selectChat(older)
            assertEquals(older, metadata.selectedChat())
            assertEquals(listOf("original"), db.sessionIds())
            assertNotNull(archive.forSession(older, unpromotedOnly = true))
            // Explicit promotion moves it into visible chats.
            assertTrue(metadata.promoteArchivedChat(older))
            assertFalse(metadata.promoteArchivedChat(older))
            assertNull(archive.forSession(older, unpromotedOnly = true))
            older
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            assertEquals(saved, metadata.selectedChat())
            assertEquals(setOf("original", saved), db.sessionIds().toSet())
            assertEquals("original", db.recentSessionPreviews().single().sessionId)
            assertNotNull(metadata.latestMessageMatch(saved, "bridge", SessionGroupFilter.All))
            SqliteInvocationStore.open(db).use { store ->
                InvocationLedger(store, DefinitionGate(), ArgumentsValidator { _, _ -> true }).deleteSession(saved)
            }
            assertNull(metadata.selectedChat())
            assertEquals(1L, metadata.taskArchives.channels().single().count)
            assertEquals(3, metadata.taskArchives.page().items.size)
        }
    }

    @Test fun taskArchiveGroupBindingRetentionPruningAndSchemaV22Migration() {
        val path = file()
        val taskId = java.util.UUID.randomUUID().toString()
        val groupId = AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            val group = metadata.createGroup("Briefings")
            db.transaction {
                db.connection.execute("DROP INDEX IF EXISTS task_archive_group")
                db.connection.execute("ALTER TABLE task_archives DROP COLUMN changed")
                db.connection.execute("ALTER TABLE task_archives DROP COLUMN status")
                db.connection.execute("ALTER TABLE task_archives DROP COLUMN group_id")
                db.connection.execute("PRAGMA user_version=22")
            }
            group.id
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            val archive = metadata.taskArchives
            assertEquals(AgentDatabase.SCHEMA_VERSION.toLong(), db.connection.longValue("PRAGMA user_version"))
            fun addRun(startedAt: Long, summary: String, status: String = "COMPLETE", changed: Boolean? = null): String {
                val key = TaskArchiveKey(taskId, "Morning Brief", startedAt, channel = false, groupId = groupId)
                return archive.create(key).use {
                    it.append(0, listOf(message(Role.USER, textPart(summary))))
                    archive.record(it.sessionId, summary, status = status, changed = changed)
                    it.sessionId
                }
            }
            val r1 = addRun(1000L, "day 1")
            val r2 = addRun(2000L, "day 2 attention", status = "ATTENTION")
            val r3 = addRun(3000L, "day 3 promoted")
            val r4 = addRun(4000L, "day 4", changed = true)
            val r5 = addRun(5000L, "day 5")
            // Bound group tasks appear in channels even when channel=false.
            val channel = archive.channels().single()
            assertEquals(taskId, channel.id)
            assertEquals(groupId, channel.groupId)
            assertEquals(5L, channel.count)
            assertEquals("day 5", channel.latestExcerpt)
            // Promoting inherits the task's bound group automatically.
            assertTrue(metadata.promoteArchivedChat(r3))
            assertEquals(groupId, metadata.groupForSession(r3)?.id)
            assertEquals(listOf(r3), metadata.page(groupFilter = SessionGroupFilter.Group(groupId)).sessions.map { it.sessionId })
            // Retention pruning keeps newest 2 unpromoted (r5, r4), skips ATTENTION (r2), skips promoted (r3), and skips excluded IDs.
            assertEquals(listOf(r1), archive.staleUnpromotedSessions(taskId, keepCount = 2))
            assertTrue(archive.staleUnpromotedSessions(taskId, keepCount = 2, excludeSessionIds = setOf(r1)).isEmpty())
            // Deleting the group clears task_archives.group_id cleanly without losing archived runs.
            metadata.deleteGroup(groupId)
            assertNull(archive.forSession(r5, unpromotedOnly = true)?.key?.groupId)
            assertEquals(5, archive.page(taskId).items.size)
        }
    }

    @Test fun messageTimesSurvivePagingAndForksWithoutInventingLegacyTimes() {
        val path = file()
        val input = message(Role.USER, textPart("same"))
        val reply = message(Role.ASSISTANT, textPart("same"))
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "old").use { it.append(0, listOf(input, reply)) }
            db.transaction {
                db.connection.execute("DROP TABLE chat_message_times")
                db.connection.execute("PRAGMA user_version=25")
            }
        }
        val original = AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.open(db, "old").use { disk ->
                assertTrue(disk.recent().messageTimes.isEmpty())
                val before = System.currentTimeMillis()
                disk.append(1, listOf(input))
                val accepted = disk.latestAppendedTime()
                assertTrue(accepted.getValue(2L) in before..System.currentTimeMillis())
                disk.append(2, listOf(reply))
                disk.append(3, listOf(input))
                val page = disk.recent(1)
                assertEquals(setOf(4L), page.messageTimes.keys)
                assertEquals(setOf(2L, 3L), disk.page(page.older, 4).messageTimes.keys)
                assertEquals(accepted.getValue(2L), disk.recent().messageTimes[2L])
                db.transaction { db.connection.execute("UPDATE chat_message_times SET sent_at=1234 WHERE message_index=4") }
                for (name in listOf("regen", "edit")) {
                    SqliteRunHistory.create(db, name).use { target ->
                        target.appendChatFork(disk.runSnapshot().messages, RunIdentity(name, name, "run"),
                            ChatTaskContext(name, "same", 4), disk, editedInput = name == "edit")
                    }
                }
                disk.recent().messageTimes
            }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            for (id in listOf("old", "regen", "edit")) SqliteRunHistory.open(db, id).use { disk ->
                val times = disk.recent().messageTimes
                assertEquals(original - 4L, times - 4L)
                if (id == "edit") assertTrue(times.getValue(4L) > 1234L) else assertEquals(1234L, times[4L])
            }
        }
    }

    @Test fun replyModelsFollowMessagePositionsAcrossUpgradePagingForkAndReopen() {
        val path = file()
        val input = message(Role.USER, textPart("same"))
        val reply = message(Role.ASSISTANT, textPart("same"))
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "old").use { it.append(0, listOf(input, reply)) }
            db.transaction {
                db.connection.execute("DROP TABLE chat_reply_models")
                db.connection.execute("PRAGMA user_version=20")
            }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.open(db, "old").use { disk ->
                assertTrue(disk.recent().replyModels.isEmpty())
                for (model in listOf("small", "primary")) {
                    disk.append(disk.revision(), listOf(input))
                    disk.appendChatStep(disk.revision(), listOf(reply), model)
                }
                val page = disk.recent(2)
                assertEquals(mapOf(5L to "primary"), page.replyModels)
                assertEquals(mapOf(3L to "small"), disk.page(page.older, 2).replyModels)
                SqliteRunHistory.create(db, "fork").use { target ->
                    target.appendChatFork(disk.runSnapshot().messages.take(5), RunIdentity("fork", "fork", "run"),
                        ChatTaskContext("fork", "same", 4), disk)
                }
            }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.open(db, "old").use { disk ->
                assertEquals(mapOf(3L to "small", 5L to "primary"), disk.recent().replyModels)
                assertEquals(List(3) { listOf(input, reply) }.flatten(), disk.snapshot().messages)
            }
            SqliteRunHistory.open(db, "fork").use { disk ->
                assertEquals(mapOf(3L to "small"), disk.recent().replyModels)
                assertTrue(disk.replyModels(5, 1).isEmpty())
            }
        }
    }

    @Test fun matchingUsesOnlyVisibleCommittedMessagesAndLeavesTheWriterBound() {
        AgentDatabase.open(file(), BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            val all = SessionGroupFilter.All
            val loose = SessionGroupFilter.Ungrouped
            SqliteRunHistory.create(db, "trip").use { disk ->
                disk.append(0, listOf(message(Role.USER, textPart("bridge")),
                    message(Role.ASSISTANT, textPart("Walk over the bridge"))))
                val hit = assertNotNull(metadata.latestMessageMatch("trip", "Bridge", loose))
                assertEquals(1L, hit.absoluteIndex)
                assertFailsWith<IllegalStateException> { SqliteRunHistory.open(db, "trip") }
                val group = SessionGroupFilter.Group(metadata.createGroup("Travel", "trip").id)
                assertNull(metadata.latestMessageMatch("trip", "bridge", loose))
                assertFalse(metadata.containsMatch(hit, loose))
                assertTrue(metadata.containsMatch(hit, group))
                var checks = 0
                assertNull(metadata.latestMessageMatch("trip", "bridge", group) {
                    assertFalse(Thread.holdsLock(db))
                    if (++checks == 2) disk.append(1, listOf(message(Role.USER, textPart("updated"))))
                })
                assertFalse(metadata.containsMatch(hit, all))
                assertEquals(2L, disk.revision())
                SqliteRunHistory.createDelegated(db, "trip").use { child ->
                    child.append(0, listOf(message(Role.USER, textPart("bridge"))))
                    assertNull(metadata.latestMessageMatch(child.sessionId, "bridge", all))
                }
                assertFailsWith<kotlinx.coroutines.CancellationException> {
                    metadata.latestMessageMatch("trip", "absent", group) {
                        if (++checks > 5) throw kotlinx.coroutines.CancellationException()
                    }
                }
            }
            SqliteRunHistory.open(db, "trip").use { disk ->
                assertEquals(1L, metadata.latestMessageMatch("trip", "bridge", all)?.absoluteIndex)
                assertEquals(2L, disk.revision())
            }
        }
    }

    @Test fun version19KeepsLegacyChatsAndNewDelegationNeverOccupiesAChatSlot() {
        val file = file()
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            for (id in listOf("chat", "sub-existing")) SqliteRunHistory.create(db, id).close()
            db.transaction {
                db.connection.execute("DROP TABLE delegated_sessions")
                db.connection.execute("DROP TABLE chat_selection")
                db.connection.execute("PRAGMA user_version=19")
            }
        }
        val children = AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            assertFailsWith<IllegalArgumentException> { SqliteRunHistory.createDelegated(db, "gone") }
            List(8) { index ->
                SqliteRunHistory.createDelegated(db, "chat").use { child ->
                    child.append(0, listOf(message(Role.USER, textPart("private task $index"))))
                    child.sessionId
                }
            }
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            assertFalse(metadata.isDelegated("sub-existing"))
            assertTrue(children.all(metadata::isDelegated))
            assertNull(metadata.selectedChat())
            metadata.selectChat("chat")
            assertFailsWith<IllegalArgumentException> { metadata.selectChat(children.first()) }
            assertEquals("chat", metadata.selectedChat())
            assertFailsWith<IllegalArgumentException> { SqliteRunHistory.createDelegated(db, children.first()) }
            assertEquals(listOf("sub-existing", "chat"), db.sessionIds())
            assertEquals(db.sessionIds().toSet(), db.recentSessionPreviews().map { it.sessionId }.toSet())
            assertTrue(metadata.page(query = "private task").sessions.isEmpty())
            val first = metadata.page(limit = 1)
            assertTrue(first.hasMore)
            assertEquals("chat", metadata.page(first.cursor, limit = 1).sessions.single().sessionId)
            SqliteInvocationStore.open(db).use { store ->
                val ledger = InvocationLedger(store, DefinitionGate(), ArgumentsValidator { _, _ -> true })
                SqliteRunHistory.open(db, children.last()).use {
                    assertFailsWith<IllegalStateException> { ledger.deleteSession("chat") }
                    assertTrue(children.none(store::isSessionDeleted))
                }
                ledger.deleteSession("chat")
                assertNull(metadata.selectedChat())
                assertTrue(children.all(store::isSessionDeleted))
                assertEquals(listOf("sub-existing"), db.sessionIds())
                assertTrue(store.delegatedSessions("chat").isEmpty())
            }
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            assertEquals(listOf("sub-existing"), db.sessionIds())
            assertTrue(children.all(db::isSessionDeleted))
        }
    }

    @Test fun version16ProjectsMigrateWithoutChangingMembershipAndKeepEditsIsolated() {
        val file = file()
        val group = AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            for (id in listOf("a", "b")) SqliteRunHistory.create(db, id).close()
            val group = SessionMetadataStore(db).createGroup("Project", "a")
            db.transaction {
                db.connection.execute("DROP TABLE session_project_runs")
                db.connection.execute("ALTER TABLE session_groups DROP COLUMN working_directory")
                db.connection.execute("ALTER TABLE session_groups DROP COLUMN instructions")
                db.connection.execute("PRAGMA user_version=16")
            }
            group
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = SessionMetadataStore(db)
            assertEquals(group, store.groupForSession("a"))
            assertNull(store.groupForSession("b"))
            assertTrue(store.updateProject(group, "  Use SI units.\r\nKeep tables. ", ""))
            assertFalse(store.updateProject(group, "stale", ""))
            assertFailsWith<IllegalArgumentException> { store.updateProject(group, "x\u0000y", "") }
            assertFailsWith<IllegalArgumentException> { normalizedProjectInstructions("🌏".repeat(4001)) }
            assertEquals("🌏".repeat(4000), normalizedProjectInstructions("🌏".repeat(4000)))
            store.assignGroupToSessions(setOf("a", "b"), group.id)
            store.renameGroup(group.id, "Research")
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = SessionMetadataStore(db)
            val updated = group.copy(name = "Research", instructions = "Use SI units.\nKeep tables.")
            assertEquals(updated, store.groupForSession("a"))
            assertEquals(updated, store.groupForSession("b"))
            store.assignGroup("a", null)
            assertNull(store.groupForSession("a"))
            assertTrue(store.updateProject(updated, "", ""))
            assertEquals("", store.groupForSession("b")?.instructions)
            store.deleteGroup(group.id)
            assertNull(store.groupForSession("b"))
            assertFalse(store.updateProject(group, "stale", ""))
        }
    }

    @Test fun chatForksKeepOnlyTheSourceMembershipAcrossReopenAndLaterMoves() {
        val path = file()
        val messages = listOf(message(Role.USER, textPart("Question")), message(Role.ASSISTANT, textPart("Answer")))
        val directory = path.resolveSibling("workspace").toAbsolutePath().toString()
        val branches = listOf("reply", "edit", "regen")
        val project = AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            SqliteRunHistory.create(db, "source").use { source ->
                source.append(0, messages)
                val group = metadata.createGroup("Research", source.sessionId)
                assertTrue(metadata.updateProject(group, "Use SI units", directory))
                metadata.rememberRunDirectory(source.sessionId, "old-run", directory)
                metadata.rename(source.sessionId, "Original")
                metadata.pin(source.sessionId, true)
                for (id in branches) SqliteRunHistory.create(db, id).use { target ->
                    if (id == "reply") target.appendReplyBranch(messages, source)
                    else target.appendChatFork(messages.take(1), RunIdentity(id, id, "new-run"),
                        ChatTaskContext(id, "Question", 0), source, editedInput = id == "edit")
                }
                metadata.assignGroup(source.sessionId, null)
                SqliteRunHistory.create(db, "loose").use { it.appendReplyBranch(messages, source) }
                group.copy(instructions = "Use SI units", workingDirectory = directory)
            }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            assertNull(metadata.groupForSession("loose"))
            assertNull(metadata.groupForSession("source"))
            assertEquals(branches.toSet(), metadata.page(groupFilter = SessionGroupFilter.Group(project.id))
                .sessions.map { it.sessionId }.toSet())
            for (id in branches) {
                assertEquals(project, metadata.groupForSession(id))
                assertEquals("", metadata.runDirectory(id, "old-run"))
                assertFalse(db.sessionPreview(id).pinned)
                assertNull(db.sessionPreview(id).customTitle)
            }
            assertTrue(metadata.updateProject(project, "Use the new style", ""))
            assertEquals("Use the new style", metadata.groupForSession("reply")?.instructions)
            metadata.deleteGroup(project.id)
            branches.forEach { assertNull(metadata.groupForSession(it)) }
        }
    }

    @Test fun version17WorkspaceAndPendingDirectorySurviveMovesAndReopen() {
        val file = file()
        val directory = file.resolveSibling("original").toAbsolutePath().toString()
        val other = file.resolveSibling("different").toAbsolutePath().toString()
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "chat").close()
            val store = SessionMetadataStore(db)
            val group = store.createGroup("group", "chat")
            assertTrue(store.updateProject(group, "brief", ""))
            db.transaction {
                db.connection.execute("DROP TABLE session_project_runs")
                db.connection.execute("ALTER TABLE session_groups DROP COLUMN working_directory")
                db.connection.execute("PRAGMA user_version=17")
            }
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = SessionMetadataStore(db)
            val before = requireNotNull(store.groupForSession("chat"))
            assertEquals("brief", before.instructions)
            assertEquals("", before.workingDirectory)
            assertFailsWith<IllegalArgumentException> { store.updateProject(before, "", "../relative") }
            assertTrue(store.updateProject(before, before.instructions, directory))
            assertFalse(store.updateProject(before, "stale", other))
            store.rememberRunDirectory("chat", "run", directory)
            store.createGroup("moved", "chat")
            assertEquals(directory, store.listGroups().single { it.id == before.id }.workingDirectory)
            store.deleteGroup(before.id)
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = SessionMetadataStore(db)
            assertEquals(directory, store.runDirectory("chat", "run"))
            assertEquals("", store.runDirectory("chat", "other"))
            assertEquals("", store.runDirectory("other", "run"))
            store.rememberRunDirectory("chat", "new", other)
            store.forgetRunDirectory("chat", "run")
            assertEquals(other, store.runDirectory("chat", "new"))
            store.forgetRunDirectory("chat", "new")
            assertEquals("", store.runDirectory("chat", "new"))
        }
    }

    @Test fun versionThirteenMigrationAndUpdatedTimePersistAcrossReopen() {
        val file = file()
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db, "1-old").use { it.append(0, listOf(message(Role.USER, textPart("original")))) }
            db.transaction {
                db.connection.execute("ALTER TABLE sessions DROP COLUMN updated_at")
                db.connection.execute("PRAGMA user_version=13")
            }
        }
        var updated: Long? = null
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            assertNull(db.sessionPreview("1-old").updatedAtMillis)
            val before = System.currentTimeMillis()
            SqliteRunHistory.open(db, "1-old").use { it.append(1, listOf(message(Role.USER, textPart("later")))) }
            updated = db.sessionPreview("1-old").updatedAtMillis
            assertNotNull(updated)
            assertTrue(updated!! in before..System.currentTimeMillis())
            assertEquals("original", db.sessionPreview("1-old").text)
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            assertEquals(updated, db.sessionPreview("1-old").updatedAtMillis)
            SqliteRunHistory.open(db, "1-old").use { assertEquals(2L, it.revision()) }
        }
    }

    @Test fun folderSearchIncludesMatchesBeyondFirstPage() {
        AgentDatabase.open(file(), BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            val group = metadata.createGroup("Research")
            for (id in listOf("a", "b", "c")) {
                SqliteRunHistory.create(db, id).use { it.append(0, listOf(message(Role.USER, textPart("unrelated")))) }
                metadata.assignGroup(id, group.id)
            }
            val first = metadata.page(query = "RESEARCH", limit = 1)
            assertEquals("c", first.sessions.single().sessionId)
            assertTrue(first.hasMore)
            val next = metadata.page(before = first.cursor, query = "research", limit = 1)
            assertEquals("b", next.sessions.single().sessionId)
        }
    }

    private fun file() = Files.createTempDirectory("session-metadata").resolve(AgentDatabase.FILE_NAME)
    @Test fun exactVersionTenMigrationPreservesAllStorageAndDurability() {
        val file = file()
        var records = emptyList<InvocationRecord>()
        var blob: BlobRef? = null
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db,"legacy").use { it.append(0,listOf(message(Role.USER,textPart("original history")))) }
            blob = SessionDocumentBlobs(db).put("legacy","blob bytes unchanged")
            MemoryStore(db).save("remember this", sourceSessionId = "legacy")
            SqliteInvocationStore.open(db).use { store ->
                val ledger = InvocationLedger(store,DefinitionGate(),ArgumentsValidator { _, _ -> true })
                val input = InvocationInput(BindingValue.copyOf(callBinding("p","r",null,0,"w")),
                    "chain","legacy","run","step",0,"{}",null,false,Risk.READ,true,"tool")
                assertIs<Mutation.Applied>(ledger.recordInvocation(input)); records = store.records()
            }
            db.transaction {
                removeGroupSchema(db)
                db.connection.execute("DROP INDEX sessions_pinned_order")
                db.connection.execute("ALTER TABLE sessions DROP COLUMN custom_title")
                db.connection.execute("ALTER TABLE sessions DROP COLUMN pinned")
                db.connection.execute("DROP TABLE sdk_blobs"); db.connection.execute("PRAGMA user_version=10")
            }
        }
        AgentDatabase.open(file,BundledSQLiteDriver()).use { db ->
            assertEquals(AgentDatabase.SCHEMA_VERSION.toLong(),db.connection.longValue("PRAGMA user_version"))
            assertEquals("wal",db.connection.textValue("PRAGMA journal_mode"))
            assertEquals(2L,db.connection.longValue("PRAGMA synchronous"))
            SqliteInvocationStore.open(db).use { assertEquals(records,it.records()) }
            assertEquals("remember this",MemoryStore(db).search().single().content)
            assertEquals("blob bytes unchanged",SessionDocumentBlobs(db).read("legacy",blob!!.id,0)!!.second.toString(Charsets.UTF_8))
            assertEquals(SessionPreview("legacy","original history"),db.sessionPreview("legacy"))
            val metadata = SessionMetadataStore(db)
            metadata.rename("legacy"," 新标题 "); metadata.pin("legacy",true)
            SqliteRunHistory.open(db,"legacy").use { assertEquals(1L,it.revision()); assertEquals("original history",(it.recent().messages.single().parts.single() as ContentPart.Text).text) }
        }
        AgentDatabase.open(file,BundledSQLiteDriver()).use { db ->
            assertEquals("新标题",db.sessionPreview("legacy").title); assertTrue(db.sessionPreview("legacy").pinned)
            SessionMetadataStore(db).rename("legacy","")
            assertEquals("original history",db.sessionPreview("legacy").title)
        }
    }
    private fun removeGroupSchema(db: AgentDatabase) {
        db.connection.execute("ALTER TABLE sessions DROP COLUMN updated_at")
        db.connection.execute("DROP INDEX sessions_group_order")
        db.connection.execute("ALTER TABLE sessions DROP COLUMN group_id")
        db.connection.execute("DROP TABLE session_groups")
    }

    @Test fun versionElevenMigrationAndGroupDeletionPreserveSessionsAndRevisions() {
        val file = file()
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            for (id in listOf("a", "b", "c")) SqliteRunHistory.create(db, id).use {
                it.append(0, listOf(message(Role.USER, textPart("history $id"))))
            }
            SessionMetadataStore(db).apply { pin("a", true); rename("a", "old title") }
            db.transaction {
                removeGroupSchema(db)
                db.connection.execute("DROP TABLE sdk_blobs"); db.connection.execute("PRAGMA user_version=11")
            }
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = SessionMetadataStore(db)
            assertEquals(AgentDatabase.SCHEMA_VERSION.toLong(), db.connection.longValue("PRAGMA user_version"))
            assertEquals(SessionPreview("a", "history a", "old title", true), db.sessionPreview("a"))
            val group = store.createGroup(" Work ", "a")
            assertEquals("Work", group.name)
            store.assignGroup("c", group.id)
            val filter = SessionGroupFilter.Group(group.id)
            val first = store.page(query = "HISTORY", limit = 1, groupFilter = filter)
            assertEquals(listOf("a"), first.sessions.map { it.sessionId })
            assertTrue(first.hasMore)
            val next = store.page(first.cursor, "history", 1, filter)
            assertEquals(listOf("c"), next.sessions.map { it.sessionId })
            assertFalse(next.hasMore)
            assertEquals("b", store.page(groupFilter = SessionGroupFilter.Ungrouped).sessions.single().sessionId)
            store.renameGroup(group.id, "Archive")
            assertEquals("Archive", store.listGroups().single().name)
            store.deleteGroup(group.id)
            assertTrue(store.listGroups().isEmpty())
            assertEquals(3, store.page(groupFilter = SessionGroupFilter.Ungrouped).sessions.size)
            for (id in listOf("a", "b", "c")) SqliteRunHistory.open(db, id).use {
                assertEquals(1L, it.revision())
                assertEquals("history $id", (it.recent().messages.single().parts.single() as ContentPart.Text).text)
            }
        }
    }

    @Test fun firstTitleRequiresTheSameCommittedHistoryAndAnUnnamedChat() {
        val path = file()
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            SqliteRunHistory.create(db, "chat").use { history ->
                history.append(0, listOf(message(Role.USER, textPart("First"))))
                assertFalse(metadata.applyFirstTitle("chat", 0L, "Stale"))
                assertFalse(metadata.applyFirstTitle("absent", 1L, "Missing"))
                metadata.rename("chat", "Custom")
                assertFalse(metadata.applyFirstTitle("chat", 1L, "Replace"))
                assertEquals("Custom", db.sessionPreview("chat").customTitle)
                metadata.rename("chat", null)
                assertTrue(metadata.applyFirstTitle("chat", 1L, "First title"))
                assertFalse(metadata.applyFirstTitle("chat", 1L, "Second title"))
                assertEquals(1L, history.revision())
            }
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            assertEquals("First title", db.sessionPreview("chat").customTitle)
        }
    }

    @Test fun pinBatchChecksEveryMemberAndSurvivesReopening() {
        val path = file()
        val ids = setOf("one", "two")
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            for (id in ids) SqliteRunHistory.create(db, id).close()
            val metadata = SessionMetadataStore(db)
            metadata.pin("one", true)
            assertFailsWith<IllegalArgumentException> { metadata.pinSessions(ids + "missing", false) }
            assertTrue(db.sessionPreview("one").pinned)
            metadata.pinSessions(ids, true)
        }
        AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
            val metadata = SessionMetadataStore(db)
            assertTrue(ids.all { db.sessionPreview(it).pinned })
            metadata.pinSessions(ids, false)
            assertTrue(ids.none { db.sessionPreview(it).pinned })
        }
    }

    @Test fun batchMovesValidateAllMembersAndPersistWithoutLosingPinsOrHistory() {
        val file = file()
        val ids = setOf("first", "second")
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            for (id in ids) SqliteRunHistory.create(db, id).use {
                it.append(0, listOf(message(Role.USER, textPart("history $id"))))
            }
            val store = SessionMetadataStore(db)
            store.pin("first", true)
            val group = store.createGroupForSessions("Work", ids)
            assertFailsWith<IllegalArgumentException> { store.assignGroupToSessions(ids + "missing", null) }
            assertFailsWith<IllegalArgumentException> { store.createGroupForSessions("Partial", ids + "missing") }
            assertFailsWith<IllegalArgumentException> { store.assignGroupToSessions(ids, "missing") }
            assertEquals(listOf(group), store.listGroups())
            assertTrue(ids.all { db.sessionPreview(it).groupId == group.id })
            store.assignGroupToSessions(ids, null)
            assertTrue(ids.all { db.sessionPreview(it).groupId == null })
            store.assignGroupToSessions(ids, group.id)
        }
        AgentDatabase.open(file, BundledSQLiteDriver()).use { db ->
            val store = SessionMetadataStore(db)
            val rows = store.page(groupFilter = SessionGroupFilter.Group(store.listGroups().single().id)).sessions
            assertEquals(ids, rows.map { it.sessionId }.toSet())
            assertTrue(rows.first().pinned)
            for (row in rows) {
                assertEquals("history ${row.sessionId}", row.text)
                SqliteRunHistory.open(db, row.sessionId).use { assertEquals(1L, it.revision()) }
            }
        }
    }

    @Test fun invalidGroupChangesLeaveTheStoreUsable() {
        AgentDatabase.open(file(), BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db,"live").close()
            SqliteRunHistory.create(db,"deleted").close()
            db.transaction { db.markSessionDeleted("deleted") }
            val store = SessionMetadataStore(db)
            val work = store.createGroup("Étude")
            val other = store.createGroup("🐈".repeat(48))
            for (bad in listOf(" ", "🐈".repeat(49), "A\u202eB", "A\nB", "\ud800", "étude")) {
                assertFailsWith<IllegalArgumentException> { store.createGroup(bad) }
            }
            assertFailsWith<IllegalArgumentException> { store.renameGroup(other.id, "ÉTUDE") }
            assertFailsWith<IllegalArgumentException> { store.assignGroup("live", "missing") }
            assertFailsWith<IllegalArgumentException> { store.assignGroup("deleted", work.id) }
            assertFailsWith<IllegalArgumentException> { store.createGroup("partial", "missing") }
            repeat(SESSION_GROUP_LIMIT - 2) { store.createGroup("g$it") }
            assertFailsWith<IllegalArgumentException> { store.createGroup("overflow") }
            assertEquals(SESSION_GROUP_LIMIT, store.listGroups().size)
            store.assignGroup("live", work.id)
            store.assignGroup("live", null)
            assertNull(db.sessionPreview("live").groupId)
        }
    }

    @Test fun pinnedPaginationAndSearchReachOlderSessionsWithoutDuplicates() {
        AgentDatabase.open(file(),BundledSQLiteDriver()).use { db ->
            repeat(125) { n -> SqliteRunHistory.create(db,n.toString().padStart(3,'0')).use {
                it.append(0,listOf(message(Role.USER,textPart("preview $n"))))
            } }
            val store = SessionMetadataStore(db)
            store.pin("000",true); store.pin("002",true); store.rename("000","Custom needle")
            val first = store.page(); val second = store.page(first.cursor); val third = store.page(second.cursor)
            assertEquals(listOf("002","000"),first.sessions.take(2).map { it.sessionId })
            assertEquals(125,(first.sessions+second.sessions+third.sessions).map { it.sessionId }.distinct().size)
            assertFalse(third.hasMore)
            assertEquals("000",store.page(query="NEEDLE").sessions.single().sessionId)
            assertEquals("001",store.page(query="preview 1",limit=100).sessions.last().sessionId)
            assertEquals("000",store.page(query="preview 0").sessions.single().sessionId)
            store.pin("000",false); assertEquals("002",store.page().sessions.first().sessionId)
        }
    }
    @Test fun invalidTitlesDoNotPoisonDatabaseAndUnicodeLimitIsByCodePoint() {
        AgentDatabase.open(file(),BundledSQLiteDriver()).use { db ->
            SqliteRunHistory.create(db,"s").close()
            val store = SessionMetadataStore(db)
            for (value in listOf("   ","a\nb","a\u202eb","x".repeat(121),"\ud800"))
                assertFailsWith<IllegalArgumentException> { store.rename("s",value) }
            store.rename("s","🐈".repeat(120)); assertEquals("🐈".repeat(120),db.sessionPreview("s").title)
            store.rename("s",null); assertNull(db.sessionPreview("s").title)
            assertFails { store.rename("missing","title") }; store.pin("s",true)
        }
    }
}
