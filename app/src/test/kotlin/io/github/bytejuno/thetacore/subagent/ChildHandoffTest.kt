package io.github.bytejuno.thetacore.subagent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ChildHandoffTest {
    @Test fun escapingAndFramingStayInBudgetForEveryLegalFanIn() {
        val noisy = "\u0001\n\"\\😀中文".repeat(600)
        for (count in 1..63) {
            val inputs = (count downTo 1).map { it to if (it % 3 == 0) "short" else noisy }
            val encoded = handoffData(inputs).toString()
            assertTrue("$count: ${encoded.length}", encoded.length <= 4096)
            assertEquals(encoded, encoded.toByteArray().decodeToString())
            val rows = Json.parseToJsonElement(encoded).jsonObject
            assertEquals(inputs.map { it.first.toString() }, rows.keys.toList())
            for ((key, original) in inputs) {
                val excerpt = rows.getValue(key.toString()).jsonPrimitive.content
                assertTrue(excerpt.length <= 4096 / count)
                if (original == "short") assertEquals(original, excerpt) else {
                    assertTrue(excerpt.endsWith("…"))
                    assertTrue(original.startsWith(excerpt.dropLast(1)))
                }
            }
        }
    }

    @Test fun preservesSmallInputsAndTheOldPerTaskDisclosureLimit() {
        val exact = "x".repeat(4088)
        assertEquals(4096, handoffData(listOf(1 to exact)).toString().length)
        assertEquals(exact, handoffData(listOf(1 to exact)).getValue("1").jsonPrimitive.content)
        val data = handoffData(listOf(1 to "a".repeat(2046) + "😀hidden", 2 to "quoted\"\ntext"))
        assertEquals("a".repeat(2046) + "…", data.getValue("1").jsonPrimitive.content)
        assertEquals("quoted\"\ntext", data.getValue("2").jsonPrimitive.content)
        assertEquals("{\"4\":\"merged\"}", handoffData(listOf(4 to "merged")).toString())
    }
}
