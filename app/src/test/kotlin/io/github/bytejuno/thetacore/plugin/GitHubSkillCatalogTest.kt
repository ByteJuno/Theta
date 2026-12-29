package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class GitHubSkillCatalogTest {
    private val sha = "a".repeat(40)
    private val tree = "b".repeat(40)
    private val revision = buildJsonObject {
        put("sha", sha)
        putJsonObject("commit") { putJsonObject("tree") { put("sha", tree) } }
    }

    private fun listing(vararg paths: String) = buildJsonObject {
        put("sha", tree)
        put("truncated", true)
        putJsonArray("tree") {
            paths.forEach { path ->
                addJsonObject { put("type", "blob"); put("mode", "100644"); put("path", path) }
            }
            addJsonObject { put("type", "blob"); put("mode", "120000"); put("path", "link/SKILL.md") }
        }
    }

    @Test fun curatedUsesKnownRepoAndExactPrefix() {
        val query = GitHubSkillQuery.from(buildJsonObject {}, true)
        val result = inspectSkillTree(query) { path ->
            when (path) {
                "repos/openai/skills/commits/HEAD" -> revision
                "repos/openai/skills/git/trees/$tree?recursive=1" -> listing(
                    "skills/.curated/demo/SKILL.md", "skills/.curated-2/no/SKILL.md", "other/SKILL.md")
                else -> error(path)
            }
        }
        assertEquals(listOf(GitHubSkillChoice("openai/skills", sha, "skills/.curated/demo")),
            githubSkillChoices(result.toString()))
        assertTrue(result.getValue("treeTruncated").jsonPrimitive.boolean)
        assertFalse(result.getValue("installed").jsonPrimitive.boolean)
    }

    @Test fun validatedDirectoryListExcludesLinksAndTraversal() {
        val query = GitHubSkillQuery.from(buildJsonObject { put("repository", "https://github.com/demo/project.git") }, false)
        val result = inspectSkillTree(query) { if (it.contains("commits/")) revision else listing(
            "SKILL.md", "a/SKILL.md", "a/SKILL.md", "README.md", "b/../c/SKILL.md", "scripts/run", "x/SKILL.md.txt") }
        val list = githubSkillChoices(result.toString())
        assertEquals(listOf("", "a"), list.map { it.path })
        assertEquals("demo/project/$sha/SKILL.md", list.first().relativeUrl)
    }

    @Test fun paginatedResultKeepsCommitAndOffset() {
        val dirs = listing(*(1..15).map { "d$it/SKILL.md" }.toTypedArray())
        fun page(offset: Int) = inspectSkillTree(GitHubSkillQuery("test/source", sha, "", offset)) {
            if (it.contains("commits/")) revision else dirs
        }
        val first = page(0)
        val second = page(first.getValue("nextOffset").jsonPrimitive.int)
        assertEquals(12, githubSkillChoices(first.toString()).size)
        assertEquals(3, githubSkillChoices(second.toString()).size)
        assertFalse(second.containsKey("nextOffset"))
        assertEquals(15, (githubSkillChoices(first.toString()) + githubSkillChoices(second.toString())).distinct().size)
    }

    @Test fun rejectsForeignUrlsBadPathsAndCuratedOverrides() {
        for (input in listOf("owner", "user/..", "owner/repo/sub", "https://other.org/a/b", "owner/repo?token=bad")) {
            assertThrows(IllegalArgumentException::class.java) {
                GitHubSkillQuery.from(buildJsonObject { put("repository", input) }, false)
            }
        }
        for (path in listOf("..", "/absolute", "a/b/../c", "a\\b", "a%2fb", "a?b", "a#tag")) {
            assertThrows(IllegalArgumentException::class.java) { GitHubSkillChoice("a/b", sha, path) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            GitHubSkillQuery.from(buildJsonObject { put("repository", "a/b") }, true)
        }
        assertTrue(githubSkillChoices("""{"repository":"a/b","commitSha":"main","directories":[""]}""").isEmpty())
        assertTrue(githubSkillChoices("not JSON").isEmpty())
    }

    @Test fun rejectsChangedCommitOrTree() {
        assertThrows(IllegalArgumentException::class.java) {
            inspectSkillTree(GitHubSkillQuery("a/b", "c".repeat(40), "", 0)) { revision }
        }
        assertThrows(IllegalArgumentException::class.java) {
            inspectSkillTree(GitHubSkillQuery("a/b", sha, "", 0)) { if (it.contains("commits/")) revision else buildJsonObject { put("sha", sha) } }
        }
    }

    private fun importer(server: MockWebServer) = SkillSourceImporter(
        githubApiBase = server.url("/api").toString(), githubRawBase = server.url("/raw").toString(),
        allowInsecureLoopbackForTest = true,
    )

    @Test fun selectedPreviewPinsOneFileAndDisplaysExactPackagedMarkdown() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body(revision.toString()).build())
            server.enqueue(MockResponse.Builder().body(listing("demo/SKILL.md").toString()).build())
            server.enqueue(MockResponse.Builder().body("# Review\n\nReview cafe\u0301 changes.").build())
            val source = importer(server)
            val result = source.inspectGitHub(GitHubSkillQuery("owner/repo", "HEAD", "", 0))
            val choice = githubSkillChoices(result.toString()).single()
            val preview = source.fetchSelectedSkill(choice)
            assertEquals(1, preview.skills.size)
            var actual: String? = null
            validatePluginDataZip(preview.zipBytes, THETA_API_LEVEL, PluginDataLimits()) { path, content ->
                if (path.endsWith("/SKILL.md")) actual = content.decodeToString()
            }
            assertNotNull(actual)
            assertEquals(preview.reviewMarkdown, actual)
            assertEquals(3, server.requestCount)
            assertEquals("/api/repos/owner/repo/commits/HEAD", server.takeRequest().url.encodedPath)
            assertEquals("/api/repos/owner/repo/git/trees/$tree", server.takeRequest().url.encodedPath)
            assertEquals("/raw/owner/repo/$sha/demo/SKILL.md", server.takeRequest().url.encodedPath)
        }
    }

    @Test fun unattendedRequestsCannotFetchAndReadToolNeverInstalls() = runBlocking {
        var requests = 0
        val tool = GitHubSkillCatalogTool(true) {
            requests++
            buildJsonObject { put("installed", false) }
        }
        fun environment(background: Boolean) = io.github.bytejuno.thetacore.sdk.ToolEnv(
            "run", "session", "call", background, { _, _ -> })
        val args = buildJsonObject {}
        assertTrue(tool.call(args, environment(true)).isError)
        assertEquals(0, requests)
        val result = tool.call(args, environment(false))
        assertFalse(result.isError)
        assertEquals(1, requests)
        assertEquals(io.github.bytejuno.thetacore.sdk.ToolEffect.NONE, result.effect)
    }

    @Test fun noFallbackOnRedirectOrMissingDocument() {
        MockWebServer().use { server ->
            server.start()
            val source = importer(server)
            val choice = GitHubSkillChoice("owner/repo", sha, "demo")
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/different").build())
            server.enqueue(MockResponse.Builder().code(404).build())
            repeat(2) {
                assertThrows(SkillImportException::class.java) { runBlocking { source.fetchSelectedSkill(choice) } }
            }
            assertEquals(2, server.requestCount)
        }
    }
}
