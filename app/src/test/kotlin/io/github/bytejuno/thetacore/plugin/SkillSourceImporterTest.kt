package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SkillSourceImporterTest {
    private fun plainZip(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out, Charsets.UTF_8).use { zip ->
            entries.forEach { (path, content) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun zipBuilderNormalizesReservedFoldersDeduplicatesAndInstallsIntoCatalog() {
        val dir = Files.createTempDirectory("theta-skill-builder").toFile()
        try {
            assertEquals("skill.learned.s_123_demo", SkillDataZipBuilder.normalizePluginId("skill.learned", "123-demo"))
            assertEquals("skill-aux", SkillDataZipBuilder.normalizeSkillFolder("AUX"))
            assertEquals("skill-con", SkillDataZipBuilder.normalizeSkillFolder("con"))

            val ensured = SkillDataZipBuilder.ensureFrontmatter("# Release Check\n\nVerify changelog.", "Release Check", "Verify changelog.")
            assertTrue(ensured.startsWith("---\n"))
            assertTrue(ensured.contains("name: \"Release Check\""))

            val zipBytes = SkillDataZipBuilder.buildPackageZip(
                pluginId = "skill.custom.release_pack",
                packageName = "Release Pack",
                version = "1.0.1",
                versionCode = 1L,
                skills = listOf(
                    SkillBundleEntry(
                        folder = "release",
                        skillMarkdown = ensured,
                        extraDocs = mapOf("checklist.md" to "# Checklist\n- Tag release"),
                    ),
                    SkillBundleEntry(
                        folder = "release",
                        skillMarkdown = SkillDataZipBuilder.ensureFrontmatter("# Release Notes\n\nDraft notes.", "Release Notes", "Draft notes."),
                    ),
                ),
            )
            val catalog = PluginDataCatalog(dir, THETA_API_LEVEL)
            val staged = catalog.stage(zipBytes.inputStream())
            val selected = catalog.install(staged, staged.sha256, true)
            val promptData = catalog.promptData(selected)
            assertEquals(2, promptData.skills.size)
            assertEquals("# Checklist\n- Tag release", catalog.readSkill(selected, "skill.custom.release_pack/release", "checklist.md"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sourceParserHandlesGithubUrlsShorthandInlineAndRejectsSsrf() {
        val importer = SkillSourceImporter()

        val shortRepo = importer.parseSource("octocat/theta-skills") as SkillSourceSpec.GitHubRepo
        assertEquals("octocat", shortRepo.owner)
        assertEquals("theta-skills", shortRepo.repo)
        assertEquals("", shortRepo.path)

        val shortSub = importer.parseSource("octocat/theta-skills/skills/review") as SkillSourceSpec.GitHubRepo
        assertEquals("skills/review", shortSub.path)

        val treeUrl = importer.parseSource("https://github.com/octocat/theta-skills/tree/main/skills/triage") as SkillSourceSpec.GitHubRepo
        assertEquals("main", treeUrl.ref)
        assertEquals("skills/triage", treeUrl.path)

        val blobMd = importer.parseSource("https://github.com/octocat/theta-skills/blob/main/skills/triage/SKILL.md") as SkillSourceSpec.RawUrl
        assertEquals("https://raw.githubusercontent.com/octocat/theta-skills/main/skills/triage/SKILL.md", blobMd.url)
        assertEquals("triage", blobMd.suggestedSlug)

        val rawZip = importer.parseSource("https://example.com/packs/triage-skill.zip") as SkillSourceSpec.ZipUrl
        assertEquals("triage-skill", rawZip.suggestedSlug)

        val inline = importer.parseSource("# Quick Summary\n\nSummarize in 3 bullets.") as SkillSourceSpec.InlineMarkdown
        assertTrue(inline.markdown.startsWith("# Quick Summary"))

        for (blocked in listOf(
            "",
            "just-one-word",
            "http://example.com/SKILL.md",
            "https://localhost/SKILL.md",
            "https://127.0.0.1/SKILL.md",
            "https://192.168.1.5/SKILL.md",
            "https://internal.local/SKILL.md",
            "https://user:pass@example.com/SKILL.md",
            "https://example.com/SKILL.md#frag",
            "file:///etc/passwd",
        )) {
            assertThrows("Expected rejection for '$blocked'", SkillImportException::class.java) {
                importer.parseSource(blocked)
            }
        }
    }

    @Test
    fun fetchPreviewFromInlineMarkdownRawUrlAndZipInstallsIntoCatalog() = runBlocking {
        val dir = Files.createTempDirectory("theta-skill-import").toFile()
        try {
            val catalog = PluginDataCatalog(dir.resolve("plugins").apply { mkdirs() }, THETA_API_LEVEL)
            val cache = dir.resolve("cache")

            // 1. Inline Markdown
            val inlinePreview = SkillSourceImporter().fetchPreview(
                "---\nname: \"PR Reviewer\"\ndescription: \"Review Kotlin pull requests carefully.\"\n---\n\n# Steps\nCheck tests first.",
            )
            assertEquals("skill.pasted.pr_reviewer", inlinePreview.pluginId)
            assertEquals(1, inlinePreview.skills.size)
            assertEquals("PR Reviewer", inlinePreview.skills.single().name)

            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                val importer = SkillSourceImporter(allowInsecureLoopbackForTest = true)

                // 2. Raw URL with 302 redirect
                server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/final/triage/SKILL.md").build())
                server.enqueue(MockResponse.Builder().body("# Issue Triage\n\nLabel and prioritize incoming issues.").build())
                val rawPreview = importer.fetchPreview(server.url("/start/SKILL.md").toString()) { 2L }
                assertEquals(3L, rawPreview.versionCode)
                assertEquals("Issue Triage", rawPreview.skills.single().name)

                // 3. Plain skill ZIP (with an invalid sibling doc filename safely ignored)
                val plainArchive = plainZip(
                    mapOf(
                        "repo-main/skills/daily-plan/SKILL.md" to "# Daily Plan\n\nPlan the top 3 priorities.",
                        "repo-main/skills/daily-plan/template.md" to "- Priority 1\n- Priority 2",
                        "repo-main/skills/daily-plan/bad%20name.md" to "ignored unsafe filename",
                    ),
                )
                server.enqueue(MockResponse.Builder().body(Buffer().write(plainArchive)).build())
                val zipPreview = importer.fetchPreview(server.url("/downloads/daily-plan.zip").toString())
                assertEquals("skill.zip.daily_plan", zipPreview.pluginId)
                assertEquals(1, zipPreview.skills.size)
                val stagedPlain = catalog.stage(zipPreview.zipBytes.inputStream())
                val installedPlain = catalog.install(stagedPlain, stagedPlain.sha256, true)
                assertEquals("- Priority 1\n- Priority 2", catalog.readSkill(installedPlain, "skill.zip.daily_plan/daily-plan", "template.md"))

                // 4. Native Theta Data ZIP pass-through
                val nativeZip = SkillDataZipBuilder.buildSingleSkillZip(
                    pluginId = "com.example.native_skill",
                    packageName = "Native Skill",
                    folder = "native",
                    skillMarkdown = SkillDataZipBuilder.ensureFrontmatter("# Native\n\nAlready packaged.", "Native", "Already packaged."),
                    versionCode = 4L,
                )
                server.enqueue(MockResponse.Builder().body(Buffer().write(nativeZip)).build())
                val nativePreview = importer.fetchPreview(server.url("/releases/native.zip").toString())
                assertEquals("com.example.native_skill", nativePreview.pluginId)
                assertEquals(4L, nativePreview.versionCode)
                assertEquals("Native Skill", nativePreview.packageName)

                // Verify installPreview temp file cleanup
                var installedFromFile = false
                val record = importer.installPreview(nativePreview, cache) { tempFile ->
                    assertTrue(tempFile.isFile)
                    installedFromFile = true
                    val s = tempFile.inputStream().use { catalog.stage(it) }
                    val sel = catalog.install(s, s.sha256, true)
                    ManagedDataRecord(PluginDataRecord(sel.manifest.id, sel.state, sel), null)
                }
                assertTrue(installedFromFile)
                assertEquals("com.example.native_skill", record.id)
                assertTrue(cache.listFiles().orEmpty().isEmpty())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fetchPreviewFromGitHubApiDirectoryAndRawFallback() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val base = server.url("").toString().trimEnd('/')
            val importer = SkillSourceImporter(
                githubApiBase = base,
                githubRawBase = base,
                allowInsecureLoopbackForTest = true,
            )

            // 1. Contents API discovers skills/alpha/SKILL.md + sibling guide.md
            server.enqueue(MockResponse.Builder().body("""[{"type":"dir","name":"skills","path":"skills"}]""").build())
            server.enqueue(MockResponse.Builder().body("""[{"type":"dir","name":"alpha","path":"skills/alpha"}]""").build())
            server.enqueue(
                MockResponse.Builder().body(
                    """[
                        {"type":"file","name":"SKILL.md","download_url":"$base/raw/alpha/SKILL.md"},
                        {"type":"file","name":"guide.md","download_url":"$base/raw/alpha/guide.md"}
                    ]""",
                ).build(),
            )
            server.enqueue(MockResponse.Builder().body("# Alpha Workflow\n\nStep-by-step alpha guide.").build())
            server.enqueue(MockResponse.Builder().body("Extra reference guide.").build())

            val apiPreview = importer.fetchPreview("octo/skill-repo")
            assertEquals("skill.github.octo_skill_repo", apiPreview.pluginId)
            assertEquals(1, apiPreview.skills.size)
            assertEquals("Alpha Workflow", apiPreview.skills.single().name)

            val dir = Files.createTempDirectory("theta-gh-skill").toFile()
            try {
                val catalog = PluginDataCatalog(dir, THETA_API_LEVEL)
                val staged = catalog.stage(apiPreview.zipBytes.inputStream())
                val selected = catalog.install(staged, staged.sha256, true)
                assertEquals("Extra reference guide.", catalog.readSkill(selected, "skill.github.octo_skill_repo/alpha", "guide.md"))
            } finally {
                dir.deleteRecursively()
            }

            // 2. Fallback to raw GitHub when API returns 403 rate limit
            server.enqueue(MockResponse.Builder().code(403).body("""{"message":"API rate limit exceeded"}""").build())
            server.enqueue(MockResponse.Builder().body("# Fallback Skill\n\nFetched via raw URL.").build())

            val fallbackPreview = importer.fetchPreview("octo/rate-limited-skill")
            assertEquals("skill.github.octo_rate_limited_skill", fallbackPreview.pluginId)
            assertEquals("Fallback Skill", fallbackPreview.skills.single().name)
        }
    }
}
