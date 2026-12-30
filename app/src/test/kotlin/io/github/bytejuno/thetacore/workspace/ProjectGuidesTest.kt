package io.github.bytejuno.thetacore.workspace

import io.github.bytejuno.thetacore.agent.ledger.normalizedProjectInstructions
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectGuidesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun welcomeChecksDirectChildMetadataOnlyAndPreviewRevalidates() {
        val root = temp.newFolder().canonicalFile
        root.resolve("subfolder").mkdir()
        root.resolve("subfolder/AGENTS.md").writeText("nested")
        root.resolve("README.md").writeText("notes")
        root.resolve("AGENTS.md").createNewFile()
        root.resolve("CLAUDE.md").mkdir()
        assertTrue(projectGuideNames(root).isEmpty())
        root.resolve("AGENTS.md").writeBytes(byteArrayOf(-1))
        assertEquals(listOf("AGENTS.md"), projectGuideNames(root))
        assertTrue(readProjectGuides(root).isEmpty())
        root.resolve("AGENTS.md").writeText("changed after discovery")
        assertEquals(listOf("changed after discovery"), readProjectGuides(root).single().paragraphs)
        assertTrue(root.resolve("AGENTS.md").delete())
        assertTrue(projectGuideNames(root).isEmpty())
        assertTrue(readProjectGuides(root).isEmpty())
    }

    @Test fun onlyRecognizedFilesAreReadAndNewlinesAreNormalized() {
        val root = temp.newFolder().canonicalFile
        root.resolve("README.md").writeText("not a guide")
        root.resolve("nested").mkdir()
        root.resolve("nested/AGENTS.md").writeText("nested")
        assertTrue(readProjectGuides(root).isEmpty())
        root.resolve("CLAUDE.md").writeText("保留步行路线\n\n附上地图")
        root.resolve("AGENTS.md").writeText("\uFEFF保留步行路线\r\n\r\n用公里\r加上用时\r\n\r\n保留步行路线")
        val guides = readProjectGuides(root)
        assertEquals(listOf("AGENTS.md", "CLAUDE.md"), guides.map { it.fileName })
        assertEquals(listOf("保留步行路线", "用公里\n加上用时"), guides.first().paragraphs)
        assertFalse(guides.any { it.truncated })
        val draft = "原有说明\n\n保留步行路线"
        val updated = appendGuideParagraphs(draft, guides.flatMap { it.paragraphs })
        assertEquals(draft + "\n\n用公里\n加上用时\n\n附上地图", updated)
        assertEquals(updated, appendGuideParagraphs(updated, guides.flatMap { it.paragraphs }))
        assertEquals(" ", appendGuideParagraphs(" ", emptyList()))
    }

    @Test fun indentedGuideIsStillRecognizedAfterSavingAndReopening() {
        val root = temp.newFolder().canonicalFile
        val paragraph = "    Run checks\n  before publishing"
        root.resolve("AGENTS.md").writeText("$paragraph\n\n${paragraph.trimStart()}")
        root.resolve("CLAUDE.md").writeText("\t${paragraph.trimStart()}")
        val guides = readProjectGuides(root)
        assertEquals(listOf(paragraph), guides.first().paragraphs)
        val chosen = guides.flatMap { it.paragraphs }
        val draft = appendGuideParagraphs("", chosen)
        assertEquals(paragraph, draft)
        val saved = normalizedProjectInstructions(draft)
        assertTrue(chosen.all { guideParagraphKey(it) in existingGuideKeys(saved) })
        assertEquals(saved, appendGuideParagraphs(saved, chosen))
        val different = "Run checks\nbefore publishing"
        assertEquals("$saved\n\n$different", appendGuideParagraphs(saved, listOf(different)))
    }

    @Test fun malformedOrEmptyContentDoesNotHideTheOtherFile() {
        val root = temp.newFolder().canonicalFile
        val first = root.resolve("AGENTS.md")
        root.resolve("CLAUDE.md").writeText("Second")
        for (bytes in listOf(byteArrayOf(-1), "\u0000".toByteArray(), "\t\r\n".toByteArray(), "a\u001bb".toByteArray())) {
            first.writeBytes(bytes)
            assertEquals(listOf("Second"), readProjectGuides(root).single().paragraphs)
        }
        assertTrue(first.delete())
        assertTrue(first.mkdir())
        assertEquals("CLAUDE.md", readProjectGuides(root).single().fileName)
        val missing = root.resolve("missing")
        assertThrows(IllegalArgumentException::class.java) { readProjectGuides(missing) }
        assertFalse(missing.exists())
    }

    @Test fun clippingAtTheByteBoundaryAndParagraphSplitsPreserveUnicode() {
        val root = temp.newFolder().canonicalFile
        val prefix = "旅行🚂".repeat(860) + "\n" + "🍊".repeat(3070)
        val guide = root.resolve("AGENTS.md")
        guide.writeText(prefix)
        val chunks = readProjectGuides(root).single().paragraphs
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.codePointCount(0, it.length) <= 4000 && it.toByteArray().toString(Charsets.UTF_8) == it })
        assertEquals(prefix, chunks.joinToString(""))
        guide.writeText("A".repeat(PROJECT_GUIDE_BYTES - 1) + "🚂not visible")
        val clipped = readProjectGuides(root).single()
        assertTrue(clipped.truncated)
        assertTrue(clipped.paragraphs.all { paragraph -> paragraph.all { it == 'A' } })
    }

    @Test fun linksAreSkippedEvenIfTheirTargetIsInTheSameFolder() {
        val root = temp.newFolder().canonicalFile
        val inside = root.resolve("notes").apply { writeText("unrelated notes") }
        val outside = temp.newFile().apply { writeText("unrelated notes") }
        val link = runCatching { Files.createSymbolicLink(root.resolve("AGENTS.md").toPath(), inside.toPath()) }
        org.junit.Assume.assumeTrue(link.isSuccess)
        Files.createSymbolicLink(root.resolve("CLAUDE.md").toPath(), outside.toPath())
        assertTrue(projectGuideNames(root).isEmpty())
        assertTrue(readProjectGuides(root).isEmpty())
    }
}
