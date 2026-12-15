package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class CharacterFilesTest {
    private val pixel = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+ip1sAAAAASUVORK5CYII=")
    private val sample = """{"spec":"chara_card_v3","spec_version":"3.0","data":{"name":"Mira","first_mes":"Hello {{user}}","alternate_greetings":["Ready?"],"creator":"Me","description":"A photographer","extensions":{"fav":true,"other":"preserved"},"character_book":{"entries":[{"enabled":false,"content":"disabled","constant":true},{"constant":true,"content":"April"},{"keys":["river"],"content":"North bank"}]},"tags":["travel","art"]}}"""

    @Test fun editPngAndJsonRoundTripPreservesExtensionsAndDoesNotDuplicateMetadata() {
        val source = CharacterFiles.read(sample.byteInputStream())
        assertTrue(source.favorite)
        val card = source.card.copy(name = "June", greeting = "Hello, {{user}}!")
        val bytes = CharacterFiles.withPortrait(pixel, card, false)
        val restored = CharacterFiles.read(bytes.inputStream())
        assertArrayEquals(bytes, restored.image)
        assertFalse(restored.favorite)
        assertEquals(card.copy(source = ""), restored.card.copy(source = ""))
        val second = CharacterFiles.withPortrait(bytes, card.copy(name = "Sora"), true)
        val updated = CharacterFiles.read(second.inputStream())
        assertEquals("Sora", updated.card.name)
        assertTrue(updated.favorite)
        assertEquals(listOf("Ready?"), updated.card.alternatives)
        assertEquals(listOf("April", "North bank"), updated.card.lore.map { it.text })
        val encoded = CharacterFiles.export(updated.card, updated.favorite)
        assertTrue(encoded.decodeToString().contains("preserved"))
        assertEquals(updated.card, CharacterFiles.read(encoded.inputStream()).card)
    }

    @Test fun classicAndV2CardsAndWorldEntriesRemainEditable() {
        val classic = CharacterFiles.read("""{"name":"A","description":"calm"}""".byteInputStream())
        assertEquals("A", classic.card.name)
        val card = CharacterCard("Nova", lore = listOf(CharacterLore(listOf("leaf"), "rain")))
        val decoded = CharacterFiles.read(CharacterFiles.export(card, true).inputStream())
        assertEquals(card, decoded.card.copy(source = "", lore = decoded.card.lore.map { it.copy(sourceIndex = null) }))
        val story = CharacterChat("id", decoded.card, "Lee", greeting = "Hi {{user}}")
        assertTrue(story.characterSystem(listOf("Leaf"), 1000L).contains("rain"))
        assertFalse(story.characterSystem(listOf("camp"), 1000L).contains("rain"))
        assertEquals("Lee and Nova", story.expand("{{USER}} and {{char}}"))
    }

    @Test fun editingOrRemovingImportedWorldEntriesKeepsDisabledEntriesAndUnknownFields() {
        val raw = sample.replace("North bank", "North bank\",\"owner\":\"archivist")
        val imported = CharacterFiles.read(raw.byteInputStream()).card
        val edit = CharacterEdit(imported = ImportedCharacter(imported, false, null))
        edit.lore.removeAt(0)
        edit.lore.single().apply { text = "South bank"; keys = "river，meadow" }
        edit.lore.add(EditableLore(CharacterLore(emptyList(), "New setting", true)))
        val bytes = CharacterFiles.export(edit.build(), true)
        val restored = CharacterFiles.read(bytes.inputStream()).card
        assertEquals(listOf("South bank", "New setting"), restored.lore.map { it.text })
        assertEquals(listOf("river", "meadow"), restored.lore.first().keys)
        assertTrue(restored.source.contains("archivist"))
        assertTrue(restored.source.contains("disabled"))
        assertFalse(restored.source.contains("April"))
        val empty = CharacterFiles.read(CharacterFiles.export(restored.copy(lore = emptyList()), false).inputStream())
        assertTrue(empty.card.lore.isEmpty())
        assertTrue(empty.card.source.contains("disabled"))
        assertFalse(empty.card.source.contains("archivist"))
    }

    @Test fun rejectOversizeCorruptOrInvalidFilesBeforeSaving() {
        for (bytes in listOf(pixel, pixel.copyOf(23), byteArrayOf(-1), ByteArray(262145),
            """{"name":false}""".toByteArray(), ("[".repeat(1000) + "]".repeat(1000)).toByteArray(),
            """{"name":"hidden\u0000"}""".toByteArray(), """{"spec":"unknown","name":"abc"}""".toByteArray())) {
            assertTrue(runCatching { CharacterFiles.read(bytes.inputStream()) }.isFailure)
        }
        val png = CharacterFiles.withPortrait(pixel, CharacterCard("Guide"), false)
        png[png.lastIndex - 15] = (png[png.lastIndex - 15] + 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { CharacterFiles.read(png.inputStream()) }
    }
}
