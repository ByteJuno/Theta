package io.github.bytejuno.thetacore.provider

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CommunityModelsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sample = """{
      "google":{"name":"Google","npm":"@ai-sdk/google","models":{"a":{"name":"Example",
        "limit":{"context":50000,"output":4000}},"b":{},"embed":{"modalities":{"output":["embedding"]}}}},
      "proxy":{"name":"Compatible","npm":"@ai-sdk/openai-compatible","api":"https://example.org/api/v1",
        "models":{"model":{},"old":{"status":"deprecated"}}},
      "invalid":{"npm":"@ai-sdk/openai-compatible","api":"https://a:secret@example.org","models":{"bad":{}}},
      "unsafe":{"npm":"@ai-sdk/openai-compatible","api":"http://example.org","models":{"bad":{}}}
    }"""

    @Test fun mapsProtocolsAndMergesByIdWithoutReplacingUserEdits() {
        val providers = communityProviders(sample)
        assertEquals(setOf("proxy", "google"), providers.map { it.id }.toSet())
        assertEquals(setOf("model"), providers.first { it.id == "proxy" }.models.keys)
        val provider = providers.single { it.protocol == "gemini" }
        assertEquals("https://generativelanguage.googleapis.com/v1beta", provider.endpoint)
        assertEquals(setOf("a", "b"), provider.models.keys)
        val existing = EnabledModel("b", "My name")
        val result = provider.addTo(listOf(existing), listOf("b", "a", "a"), null)
        assertSame(existing, result.first())
        assertEquals(2, result.size)
        assertEquals("Example", result.last().alias)
        assertEquals(50000, result.last().contextWindow)
        assertEquals(4000, result.last().catalogMaxOutputTokens)
        assertThrows(IllegalArgumentException::class.java) {
            provider.addTo(List(PROVIDER_MODEL_LIMIT) { EnabledModel("m$it") }, listOf("a"), null)
        }
    }

    @Test fun offlineSnapshotAndRefreshRecovery() {
        val file = tmp.newFile()
        val directory = CommunityModelDirectory(file) { File("src/main/assets/$COMMUNITY_ASSET").inputStream() }
        val original = directory.offline()
        assertTrue(original.size > 50)
        assertTrue(original.any { it.id == "openai" && it.models.isNotEmpty() })
        assertEquals(2, directory.refresh { sample }.size)
        assertThrows(IllegalArgumentException::class.java) { directory.refresh { "{}" } }
        assertEquals(2, directory.offline().size)
        file.writeText("{")
        assertEquals(original.size, directory.offline().size)
    }
}
