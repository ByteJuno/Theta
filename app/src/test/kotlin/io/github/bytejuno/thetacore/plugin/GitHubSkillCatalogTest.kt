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

    private fun listing(vararg paths: String, truncated: Boolean = true) = buildJsonObject {
        put("sha", tree)
        put("truncated", truncated)
        putJsonArray("tree") {
            paths.forEach { path ->
                addJsonObject { put("type", "blob"); put("mode", "100644"); put("path", path) }
            }
            addJsonObject { put("type", "blob"); put("mode", "120000"); put("path", "link/SKILL.md") }
            addJsonObject { put("type", "blob"); put("mode", "120000"); put("path", "demo/link.md") }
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

    @Test fun selectedPreviewPinsItsDocumentsAndShowsExactPackagedText() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val treeListing = listing(
                "demo/SKILL.md", "demo/README.md", "demo/references/how-to.txt",
                "demo/scripts/run.sh", "demo/assets/logo.png", "demo/references/deeper/skip.md",
                "demo/nested/SKILL.md", "demo/nested/README.md", "demo-other/README.md",
                "demo/../escape.md", truncated = false,
            )
            fun enqueueTree() {
                server.enqueue(MockResponse.Builder().body(revision.toString()).build())
                server.enqueue(MockResponse.Builder().body(treeListing.toString()).build())
            }
            enqueueTree()
            enqueueTree()
            server.enqueue(MockResponse.Builder().body("# Review\n\nReview cafe\u0301 changes.").build())
            server.enqueue(MockResponse.Builder().body("Read me.\r\nNext line.").build())
            server.enqueue(MockResponse.Builder().body("Supporting text.").build())
            val source = importer(server)
            val result = source.inspectGitHub(GitHubSkillQuery("owner/repo", "HEAD", "", 0))
            val choice = githubSkillChoices(result.toString()).first { it.path == "demo" }
            val preview = source.fetchSelectedSkill(choice)
            assertEquals(1, preview.skills.size)
            val packaged = linkedMapOf<String, String>()
            validatePluginDataZip(preview.zipBytes, THETA_API_LEVEL, PluginDataLimits()) { path, content ->
                if (path.startsWith("skills/demo/")) packaged[path.removePrefix("skills/demo/")] = content.decodeToString()
            }
            assertEquals(preview.reviewMarkdown, packaged.remove("SKILL.md"))
            assertEquals(mapOf("README.md" to "Read me.\nNext line.", "references/how-to.txt" to "Supporting text."), packaged)
            assertEquals(packaged, preview.reviewDocuments)
            assertEquals(7, server.requestCount)
            val paths = (1..7).map { server.takeRequest().url.encodedPath }
            assertEquals(listOf(
                "/api/repos/owner/repo/commits/HEAD", "/api/repos/owner/repo/git/trees/$tree",
                "/api/repos/owner/repo/commits/$sha", "/api/repos/owner/repo/git/trees/$tree",
                "/raw/owner/repo/$sha/demo/SKILL.md", "/raw/owner/repo/$sha/demo/README.md",
                "/raw/owner/repo/$sha/demo/references/how-to.txt",
            ), paths)
        }
    }

    @Test fun pinnedSelectionRejectsTruncatedTreesMissingMainAndAmbiguousOrExcessDocuments() {
        val choice = GitHubSkillChoice("owner/repo", sha, "demo")
        val invalidTrees = listOf(
            listing("demo/SKILL.md"),
            listing("demo/README.md", truncated = false),
            listing("demo/SKILL.md", "demo/Doc.md", "demo/doc.md", truncated = false),
            listing("demo/SKILL.md", *(1..9).map { "demo/doc$it.txt" }.toTypedArray(), truncated = false),
        )
        for (invalidTree in invalidTrees) {
            assertThrows(SkillImportException::class.java) {
                selectedSkillDocuments(choice) { path -> if (path.contains("commits/")) revision else invalidTree }
            }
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
            repeat(3) { attempt ->
                server.enqueue(MockResponse.Builder().body(revision.toString()).build())
                server.enqueue(MockResponse.Builder().body(listing(
                    "demo/SKILL.md", "demo/references/doc.md", truncated = false,
                ).toString()).build())
                if (attempt == 2) server.enqueue(MockResponse.Builder().body("# Review").build())
                server.enqueue(when (attempt) {
                    0 -> MockResponse.Builder().code(302).addHeader("Location", "/different").build()
                    1 -> MockResponse.Builder().code(404).build()
                    else -> MockResponse.Builder().body("a".repeat(96 * 1024 + 1)).build()
                })
                assertThrows(SkillImportException::class.java) { runBlocking { source.fetchSelectedSkill(choice) } }
            }
            assertEquals(10, server.requestCount)
        }
    }
}
