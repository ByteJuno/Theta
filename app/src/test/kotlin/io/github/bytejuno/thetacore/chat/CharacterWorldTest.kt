package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import org.junit.Assert.*
import org.junit.Test

class CharacterWorldTest {
    private fun read(book: String): CharacterChat {
        val json = """{"name":"Jun", "character_book":BOOK}""".replace("BOOK", book)
        return CharacterChat("one", CharacterFiles.read(json.byteInputStream()).card, "Kai")
    }

    @Test fun secondaryCaseBoundariesAndDepthSurviveRoundTrip() {
        val story = read("""{"scan_depth":3,"entries":[
            {"keys":["bay"],"content":"Pier","case_sensitive":true,"selective":true,"secondary_keys":["May"],
             "extensions":{"scan_depth":2,"match_whole_words":true,"extra":"custom"}}
        ]}""")
        for (lines in listOf(listOf("bay"),listOf("may bay"),listOf("May bayou"),listOf("May", "a", "bay"))) {
            assertTrue(story.world(lines, 4096).hits.isEmpty())
        }
        val result = story.world(listOf("May", "The bay."), 4096)
        assertEquals("bay + May", result.hits.single().trigger)
        assertEquals("Pier", result.text(false))
        val entry = story.card.lore.single().copy(text = "North Pier", priority = 10, before = true, depth = 4)
        val card = story.card.copy(lore = listOf(entry))
        val restored = CharacterFiles.read(CharacterFiles.export(card, true).inputStream()).card
        assertEquals(card.copy(source = ""), restored.copy(source = ""))
        assertTrue(restored.source.contains("custom"))
        assertEquals("North Pier", story.copy(card = restored).world(listOf("May", "a", "bay"), null).text(true))
    }
    @Test fun unsupportedConditionsRemainInFileWithoutTriggering() {
        val chat = read("""{"entries":[
            {"constant":true,"content":"random","extensions":{"probability":30}},
            {"constant":true,"content":"delayed","extensions":{"delay":3}},
            {"keys":["bay"],"content":"disabled","enabled":false},
            {"keys":["bay"],"content":"special","selective":true,"extensions":{"selectiveLogic":2}},
            {"keys":["/bay/i"],"content":"regex"},
            {"keys":["/bay/i"],"content":"literal","use_regex":false},
            {"constant":true,"content":"invalid probability","extensions":{"probability":120}}
        ]}""")
        assertEquals("literal", chat.world(listOf("/bay/i"), null) { false }.text(false))
        assertTrue(chat.world(listOf("bay"), null) { false }.hits.isEmpty())
        val saved = CharacterFiles.export(chat.card.copy(lore = emptyList()), false).decodeToString()
        for (value in listOf("delayed", "disabled", "special", "regex", "invalid probability")) assertTrue(value in saved)
        assertFalse("random" in saved)
        assertFalse("literal" in saved)
    }

    @Test fun recursiveRulesStopOnCyclesAndRankBeforeApplyingTheBudget() {
        val chat = read("""{"recursive_scanning":true,"token_budget":4,"entries":[
            {"keys":["red"],"content":"green","priority":1},
            {"keys":["green"],"content":"blue","priority":7,"position":"before_char"},
            {"keys":["blue"],"content":"red","priority":4},
            {"constant":true,"content":"OK"}
        ]}""")
        val preview = chat.world(listOf("RED"), null)
        assertEquals(4, preview.hits.size)
        assertEquals(3, preview.tokens)
        assertEquals("blue", preview.text(true))
        assertEquals("OK", preview.text(false))
        assertTrue(preview.hits.first().viaEntry)
        assertEquals(2, preview.hits.count { !it.included })
        assertTrue(chat.world(listOf("RED"), 0).hits.none { it.included })
        assertEquals(2, chat.copy(card = chat.card.copy(recursive = false)).world(listOf("RED"), null).hits.size)
        val actual = chat.characterSystem(listOf("RED"), null)
        assertTrue(actual.indexOf("blue") in 0 until actual.indexOf("Jun"))
        assertFalse(actual.contains("green"))
    }

    @Test fun probabilityRulesRunOncePerEntryAndSurviveRoundTrip() {
        val story = read("""{"recursive_scanning":true,"entries":[
            {"constant":true,"content":"red"},
            {"keys":["blue"],"content":"lucky","extensions":{"probability":30}},
            {"keys":["red"],"content":"blue","extensions":{"useProbability":true,"probability":100}},
            {"keys":["blue"],"content":"never","extensions":{"probability":0}}
        ]}""")
        assertEquals(listOf(100, 30, 100, 0), story.card.lore.map { it.probability })
        val chances = mutableListOf<Int>()
        val missed = story.world(listOf("blue"), null) { chance -> chances += chance; false }
        assertEquals("red\n\nblue", missed.text(false))
        assertEquals(listOf(30), chances)
        assertEquals(listOf(2, 4), missed.skippedByChance)
        assertEquals("red\n\nlucky\n\nblue", story.world(listOf("blue"), null) { true }.text(false))
        val restored = CharacterFiles.read(CharacterFiles.export(story.card, false).inputStream()).card
        assertEquals(story.card.lore.map { it.probability }, restored.lore.map { it.probability })
        assertTrue(restored.source.contains("\"probability\":30"))
        val edit = CharacterEdit(imported = ImportedCharacter(restored, false, null))
        edit.lore[0].probability = "70"
        val edited = CharacterFiles.read(CharacterFiles.export(edit.build(), false).inputStream()).card
        assertEquals(70, edited.lore.first().probability)
    }
    @Test fun upgradePreservesUnparsedRulesAndDisabledChancesRemainUntouchedWhenEditingText() {
        val card = read("""{"entries":[
            {"constant":true,"content":"variable","extensions":{"probability":35}},
            {"constant":true,"content":"fixed","extensions":{"useProbability":false,"probability":18}},
            {"constant":true,"content":"fraction","extensions":{"probability":10.5}}
        ]}""").card
        assertEquals(listOf(35, 100), card.lore.map { it.probability })
        val legacy = card.copy(importedProbabilityRules = false, lore = listOf(card.lore.last().copy(text = "edited")))
        val saved = CharacterFiles.read(CharacterFiles.export(legacy, false).inputStream()).card
        assertEquals(listOf("variable", "edited"), saved.lore.map { it.text })
        assertTrue(saved.source.contains("\"probability\":18"))
        assertTrue(saved.source.contains("fraction"))
        assertFalse(CharacterFiles.export(legacy.copy(importedProbabilityRules = true), false).decodeToString().contains("variable"))
    }

    @Test fun retryKeepsTheDrawForEachEntryEvenWhenAnEarlierRuleStartsMatching() {
        val story = read("""{"entries":[
            {"keys":["start"],"content":"one","extensions":{"probability":45}},
            {"constant":true,"content":"two","extensions":{"probability":50}}
        ]}""")
        val outcomes = (1..64).map { number ->
            val chain = "turn-$number"
            val expected = story.characterSystem(emptyList(), null, chain)
            assertEquals(expected, story.characterSystem(emptyList(), null, chain))
            assertEquals("two" in expected, "two" in story.characterSystem(listOf("start"), null, chain))
            "two" in expected
        }
        assertEquals(setOf(false, true), outcomes.toSet())
    }

    @Test fun templateRecursionIsBoundedAndPlayerNamesAreLiteral() {
        val story = CharacterChat("id", CharacterCard("Jun", description = "{{scenario}}", scenario = "{{description}}",
            examples = "<BOT> and {{user}}", greeting = "Hello, <USER>"), "{{char}}", "Pilot")
        assertEquals("Jun and {{char}}\nHello, {{char}} Pilot", story.expand("{{mesExamples}}{{newline}}{{charFirstMessage}} {{persona}}"))
        assertEquals("{{description}}", story.expand("{{description}}"))
        assertEquals("{{unknown}}", story.expand("{{// hidden}}{{unknown}}"))
        assertEquals("A", story.expand("A🚲BCD", 2))
        assertEquals(32000, story.expand("x".repeat(33000)).length)
    }
}
