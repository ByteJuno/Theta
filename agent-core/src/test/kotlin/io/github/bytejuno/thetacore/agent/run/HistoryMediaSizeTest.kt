package io.github.bytejuno.thetacore.agent.run

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.AgentDatabase
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits
import java.nio.file.Files
import kotlin.test.*

class HistoryMediaSizeTest {
    @Test fun mediaBoundsRoundTripAndOversizedPartsCannotBePublished() {
        val root = Files.createTempDirectory("history-media-size")
        val path = root.resolve(AgentDatabase.FILE_NAME)
        try {
            AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
                SqliteRunHistory.create(db, "session").use { history ->
                    history.append(0, listOf(message(Role.USER, textPart("existing history"))))
                    for (kind in MediaKind.entries) {
                        val limit = if (kind == MediaKind.IMAGE) ImageLimits.BYTES.toLong() else 16L * 1024 * 1024
                        val valid = message(Role.ASSISTANT, mediaPart(kind, blobRef("valid", "application/octet-stream", limit)))
                        assertEquals(limit, (HistoryCodec.decodeMessage(HistoryCodec.encodeMessage(valid)).parts.single() as ContentPart.Media).blob.sizeBytes)
                        // A custom implementation must obey the same write boundary as factory values.
                        val oversized = object : ContentPart.Media {
                            override val kind = kind
                            override val blob = blobRef("large", "application/octet-stream", limit + 1)
                            override val replay: ReplayData? = null
                        }
                        val invalid = message(Role.ASSISTANT, oversized)
                        assertFailsWith<IllegalArgumentException> { history.append(1, listOf(invalid)) }
                        assertFailsWith<IllegalArgumentException> { HistoryCodec.encodeMessage(invalid) }
                        assertEquals(1L, history.revision())
                    }
                    assertEquals("existing history", (history.snapshot().messages.single().parts.single() as ContentPart.Text).text)
                }
            }
            AgentDatabase.open(path, BundledSQLiteDriver()).use { db ->
                SqliteRunHistory.open(db, "session").use { history ->
                    assertEquals("existing history", (history.snapshot().messages.single().parts.single() as ContentPart.Text).text)
                }
            }
        } finally { root.toFile().deleteRecursively() }
    }
}
