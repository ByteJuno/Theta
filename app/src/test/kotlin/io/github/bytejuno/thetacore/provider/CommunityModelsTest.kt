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

    @Test fun ratesAndCapabilitiesAreScopedToProviderAndNeverCopiedIntoUserSettings() {
        val providers = communityProviders("""{
          "alpha":{"npm":"@ai-sdk/openai-compatible","api":"https://alpha.example/v1","models":{
            "a":{"name":"写作助手","reasoning":false,"cost":{"input":0,"output":0.25},"release_date":"2026-10-21"}}},
          "beta":{"npm":"@ai-sdk/openai-compatible","api":"https://beta.example/v1","models":{
            "a":{"reasoning":true,"cost":{"input":0.05,"output":4}}}}
        }""")
        val a = providers.single { it.matches("写作") }
        assertEquals("alpha", a.id)
        val detail = a.details.getValue("a")
        assertEquals(false, detail.reasoning)
        assertEquals("2026-10-21", detail.release)
        assertEquals(0.0, detail.price?.inputPerMillion)
        assertEquals(0.25, detail.price?.outputPerMillion)
        val other = providers.single { it.id == "beta" }.details.getValue("a")
        assertEquals(4.0, other.price?.outputPerMillion)
        assertEquals(true, other.reasoning)
        assertNull(other.release)
        assertEquals("a", a.addTo(emptyList(), listOf("a"), null).single().modelId)
    }

    @Test fun invalidOptionalMetadataDoesNotHideUsableModelsOrInventPrices() {
        val provider = communityProviders("""{
          "test":{"npm":"@ai-sdk/openai-compatible","api":"https://example.org","models":{
            "a":{"cost":{"input":1},"release_date":"2026-02-30","reasoning":"true"},
            "b":{"cost":{"input":-1,"output":2},"release_date":"yesterday","reasoning":[]},
            "c":{"cost":{"input":1e999,"output":0}},
            "d":{"cost":{"input":"0","output":1}}}}
        }""").single()
        assertEquals(4, provider.models.size)
        assertTrue(provider.details.values.all { it == CatalogDetails(null, null, null) })
    }

    @Test fun modelNameSearchKeepsIdsAndDoesNotIncludePreviouslyAddedAliases() {
        val c = RemoteCandidates(listOf("api-1", "api-2", "api-3"), setOf("api-2"),
            mapOf("api-1" to "Writing Lab", "api-2" to "Writing", "api-3" to "Writing"))
        assertEquals(listOf("api-3", "api-1"), c.results("WRITING", true, true))
        assertEquals(listOf("api-1"), c.results("api-1 lab", true, true))
        assertEquals(listOf("api-1", "api-3"), c.chosen(setOf("api-1", "api-2", "api-3")))
    }

    @Test fun offlineSnapshotAndRefreshRecovery() {
        val file = tmp.newFile()
        val directory = CommunityModelDirectory(file) { File("src/main/assets/$COMMUNITY_ASSET").inputStream() }
        val original = directory.offline()
        assertTrue(original.providers.size > 50)
        assertTrue(original.providers.any { it.id == "openai" && it.models.isNotEmpty() })
        assertTrue(original.providers.any { p ->
            p.details.values.any { it.price != null && it.release != null && it.reasoning != null }
        })
        assertEquals(CatalogSource.BUNDLED, original.source)
        assertNull(original.updatedAt)
        val online = directory.refresh { sample }
        assertEquals(2, online.providers.size)
        assertEquals(CatalogSource.ONLINE, online.source)
        assertTrue(requireNotNull(online.updatedAt) > 0)
        assertThrows(IllegalArgumentException::class.java) { directory.refresh { "{}" } }
        val cached = directory.offline()
        assertEquals(2, cached.providers.size)
        assertEquals(online.copy(source = CatalogSource.CACHED), cached)
        file.writeText("{")
        val fallback = directory.offline()
        assertEquals(original.providers.size, fallback.providers.size)
        assertEquals(CatalogSource.BUNDLED, fallback.source)
        assertNull(fallback.updatedAt)
    }
}
