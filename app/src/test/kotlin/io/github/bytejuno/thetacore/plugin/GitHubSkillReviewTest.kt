package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitHubSkillReviewTest {
    @get:Rule val directory = TemporaryFolder()
    private val first = GitHubSkillChoice("org/repo", "a".repeat(40), "docs/demo")
    private val second = first.copy(commit = "b".repeat(40))
    private val catalog by lazy { PluginDataCatalog(directory.root, THETA_API_LEVEL) }

    private fun preview(
        version: Long,
        text: String = "Version $version",
        extras: Map<String, String> = emptyMap(),
    ): ImportedSkillPreview {
        val markdown = "# Demo\n\n$text"
        val zip = SkillDataZipBuilder.buildSingleSkillZip(first.pluginId, "demo", "demo", markdown, version, extraDocs = extras)
        val skill = parseDataSkill(first.pluginId, "skills/demo/SKILL.md", markdown.toByteArray())
        return ImportedSkillPreview(first.pluginId, "demo", version, "demo", listOf(skill), zip, markdown, extras)
    }

    private fun install(review: GitHubSkillReview, source: ImportedSkillPreview = review.preview): SelectedPluginData {
        val staged = catalog.stage(source.zipBytes.inputStream())
        return catalog.install(staged, staged.sha256, true, review)
    }

    private fun initial() = install(GitHubSkillReview(first, null, preview(1)))
    private fun review(selected: SelectedPluginData) = GitHubSkillReview(second, catalog.previousSkill(selected), preview(2))

    @Test fun installsAndRestoresExactOriginAndShowsDocumentChanges() {
        val original = preview(1, extras = mapOf("removed.md" to "old", "same.txt" to "keep"))
        val v1 = install(GitHubSkillReview(first, null, original))
        val cold = PluginDataCatalog(directory.root, THETA_API_LEVEL)
        val restored = cold.restore { fail(it) }.single()
        assertEquals(v1, restored)
        assertEquals(first, restored.state.githubSkill)
        val replacement = preview(2, extras = mapOf("new.txt" to "new", "same.txt" to "keep"))
        val comparison = GitHubSkillReview(second, cold.previousSkill(restored), replacement)
        assertEquals(listOf("SKILL.md", "new.txt", "removed.md"), comparison.changes)
        assertEquals("old", comparison.previous!!.documents["removed.md"])
        val v2 = install(comparison)
        assertEquals(second, v2.state.githubSkill)
        assertEquals(2L, v2.state.version)
        assertEquals(comparison.digest, v2.state.confirmedSha256)
        assertEquals(comparison.documents, cold.previousSkill(v2).documents)
        assertEquals(v2, cold.restore { fail(it) }.single())
        assertEquals("keep", cold.readSkill(v1, "${first.pluginId}/demo", "same.txt"))
        assertThrows(PluginPackageException::class.java) { install(comparison) }
        assertEquals(v2, cold.restore { fail(it) }.single())
    }

    @Test fun persistedIdentityMatchesTheImporterForRootAndNestedSkills() {
        for (choice in listOf(first, first.copy(path = ""), first.copy(path = "tools/.curated/code-helper"))) {
            val key = java.security.MessageDigest.getInstance("SHA-256")
                .digest(choice.label.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
            assertEquals(SkillDataZipBuilder.normalizePluginId("skill.github", "selected_$key"), choice.pluginId)
        }
        assertThrows(IllegalArgumentException::class.java) { first.copy(path = "tools/../demo") }
        assertThrows(IllegalArgumentException::class.java) { first.copy(repository = "../demo") }
        assertThrows(IllegalArgumentException::class.java) { first.copy(commit = "HEAD") }
    }

    @Test fun legacyAndNonChatInstallationsCannotBeClaimedByMatchingId() {
        val staged = catalog.stage(preview(1).zipBytes.inputStream())
        val legacy = catalog.install(staged, staged.sha256, true)
        assertNull(legacy.state.githubSkill)
        val inventory = mutableListOf<ManagedDataRecord>()
        replaceDataInventory(inventory, mutableListOf(), catalog.managementRecord(first.pluginId), false)
        assertThrows(SkillUpdateConflict::class.java) { inventory.selectedSkill(second) }
        assertThrows(IllegalStateException::class.java) { catalog.previousSkill(legacy) }
        val fake = PreviousSkill(legacy, emptyMap())
        assertThrows(PluginPackageException::class.java) { GitHubSkillReview(second, fake, preview(2)) }
    }

    @Test fun identicalDocumentsAndMismatchedOriginsNeverUpdate() {
        val v1 = initial()
        val previous = catalog.previousSkill(v1)
        val same = GitHubSkillReview(second, previous, preview(2, "Version 1"))
        assertTrue(same.unchanged)
        assertThrows(SkillUpdateConflict::class.java) { install(same) }
        for (choice in listOf(second.copy(path = "other/demo"), second.copy(repository = "someone/repo"))) {
            assertThrows(PluginPackageException::class.java) { GitHubSkillReview(choice, previous, preview(2)) }
        }
        assertThrows(PluginPackageException::class.java) { GitHubSkillReview(second, previous, preview(3)) }
        assertEquals(v1, catalog.restore { fail(it) }.single())
    }

    @Test fun alteredArchiveAndDifferentContentAtTheSameRevisionAreRejected() {
        val v1 = initial()
        val comparison = review(v1)
        assertThrows(SkillUpdateConflict::class.java) { GitHubSkillReview(first, comparison.previous, preview(2)) }
        val archive = directory.root.resolve("plugins/${first.pluginId}/1/plugin.zip")
        archive.writeBytes(preview(1, "tampered").zipBytes)
        assertThrows(PluginPackageException::class.java) { install(comparison) }
        assertEquals(v1.state, PluginDataStateStore(directory.root).read(first.pluginId))
        assertFalse(archive.parentFile.parentFile.resolve("2/plugin.zip").exists())
    }

    @Test fun staleConfirmationRejectedAfterDisableOrUninstall() {
        val v1 = initial()
        val comparison = review(v1)
        catalog.setEnabled(first.pluginId, false)
        assertThrows(SkillUpdateConflict::class.java) { install(comparison) }
        assertFalse(catalog.restore { fail(it) }.single().state.enabled)
        catalog.beginDelete(first.pluginId)
        catalog.finishDelete(first.pluginId)
        assertThrows(SkillUpdateConflict::class.java) { install(comparison) }
        assertTrue(catalog.restore { fail(it) }.isEmpty())
    }

    @Test fun quarantinedAndSkippedPackagesAreNotReplacementTargets() {
        initial()
        val record = catalog.managementRecord(first.pluginId)
        val inventory = mutableListOf<ManagedDataRecord>()
        val pages = mutableListOf<ManagedPluginData>()
        replaceDataInventory(inventory, pages, record, false)
        assertEquals(record.selection, inventory.selectedSkill(second))
        for (blocked in listOf(record.copy(error = "bad"), record.copy(crashQuarantined = true), record)) {
            replaceDataInventory(inventory, pages, blocked, blocked == record)
            assertThrows(SkillUpdateConflict::class.java) { inventory.selectedSkill(second) }
        }
    }

    @Test fun approvalDoesNotCoverSubstitutedArchivesOrUnreviewedFiles() {
        val v1 = initial()
        val comparison = review(v1)
        assertThrows(SkillUpdateConflict::class.java) { install(comparison, preview(2, "unreviewed")) }
        val withExtra = preview(2, extras = mapOf("new.md" to "unreviewed"))
        assertThrows(PluginPackageException::class.java) {
            GitHubSkillReview(second, comparison.previous, withExtra.copy(reviewDocuments = emptyMap()))
        }
        val multi = SkillDataZipBuilder.buildPackageZip(first.pluginId, "Other", "2", 2L,
            listOf(SkillBundleEntry("demo", "# Demo"), SkillBundleEntry("extra", "# Extra")))
        assertThrows(PluginPackageException::class.java) {
            GitHubSkillReview(second, comparison.previous, preview(2).copy(zipBytes = multi))
        }
        assertEquals(v1, catalog.restore { fail(it) }.single())
        assertEquals(2L, install(comparison).state.version)
    }

    @Test fun conflictingCatalogStateIsRejectedEvenWhenVersionMatches() {
        val v1 = initial()
        val comparison = review(v1)
        val state = PluginDataStateStore(directory.root)
        state.write(first.pluginId, v1.state.copy(sha256 = "0".repeat(64), confirmedSha256 = "0".repeat(64)))
        assertThrows(SkillUpdateConflict::class.java) { install(comparison) }
        assertThrows(PluginPackageException::class.java) {
            state.write(first.pluginId, v1.state.copy(githubSkill = first.copy(path = "wrong")))
        }
    }
}
