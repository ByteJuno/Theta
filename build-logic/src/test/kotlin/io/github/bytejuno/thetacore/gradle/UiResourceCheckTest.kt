package io.github.bytejuno.thetacore.gradle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UiResourceCheckTest {
    @get:Rule val folder = TemporaryFolder()

    private fun check(hant: String, other: String = "%1\$d 條"): List<String> {
        fun resource(dir: String, body: String) {
            folder.newFolder("res", dir).resolve("chat_strings.xml").writeText("<resources>$body</resources>")
        }
        resource("values", """
            <string name="time">Time</string><string name="empty"/>
            <plurals name="matches">
                <item quantity="one">%d match</item><item quantity="other">%d matches</item>
            </plurals>
        """)
        resource("values-zh", """
            <string name="time">时间</string><string name="empty"/>
            <plurals name="matches"><item quantity="other">%d 条</item></plurals>
        """)
        resource("values-b+zh+Hant", """
            $hant<string name="empty"/>
            <plurals name="matches"><item quantity="other">$other</item></plurals>
        """)
        val errors = mutableListOf<String>()
        assertEquals(3, UiResourceCheck.checkTranslations(folder.root, errors))
        return errors
    }

    @Test fun allowsIntentionalEmptyTextAndChineseOtherOnly() {
        assertEquals(emptyList<String>(), check("""<string name="time">時間</string>"""))
    }

    @Test fun missingTraditionalTranslationFailsEvenWhenSimplifiedExists() {
        assertEquals(listOf("Missing values-b+zh+Hant key: time"), check(""))
    }

    @Test fun checksTraditionalTextAndPluralFormat() {
        val errors = check("""<string name="time"/>""", "%s 條")
        assertTrue(errors.contains("Inconsistent empty text in values-b+zh+Hant: time"))
        assertTrue(errors.contains("Mismatched format arguments in values-b+zh+Hant: plurals/matches"))
    }

    @Test fun rejectsDuplicateAndUnexpectedKeys() {
        val errors = check("""<string name="time">時間</string><string name="time">時間</string><string name="extra">額外</string>""")
        assertTrue(errors.contains("Duplicate values-b+zh+Hant key: time"))
        assertTrue(errors.contains("Missing English key for values-b+zh+Hant: extra"))
    }
}
