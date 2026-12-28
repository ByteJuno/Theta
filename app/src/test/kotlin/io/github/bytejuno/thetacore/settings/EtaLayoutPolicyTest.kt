package io.github.bytejuno.thetacore.settings

import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.homeGreeting
import org.junit.Assert.assertEquals
import org.junit.Test

class EtaLayoutPolicyTest {
    @Test fun greetingsCoverTheWholeDay() {
        val expected = listOf(
            0..5 to R.string.reading_night,
            6..8 to R.string.reading_early,
            9..11 to R.string.reading_morning,
            12..13 to R.string.reading_noon,
            14..17 to R.string.reading_afternoon,
            18..22 to R.string.reading_evening,
            23..23 to R.string.reading_night,
        )
        for ((hours, greeting) in expected) {
            for (hour in hours) assertEquals("hour $hour", greeting, homeGreeting(hour))
        }
    }

    @Test fun gridsMeasureThePaneAfterGuttersAndKeepTwoToFourColumns() {
        for (target in listOf(172.dp, 176.dp)) {
            assertEquals(2, settingsGridColumns(0.dp, target))
            assertEquals(2, settingsGridColumns(336.dp, target))
            assertEquals(2, settingsGridColumns(target * 3 - 1.dp, target))
            assertEquals(3, settingsGridColumns(target * 3, target))
            assertEquals(4, settingsGridColumns(target * 4, target))
            assertEquals(4, settingsGridColumns(1200.dp, target))
        }
        assertEquals(180.dp, settingsHorizontalCenterPadding(1200.dp))
    }

    @Test fun searchPreservesDirectoryOrderAndOmitsEmptySections() {
        assertEquals(listOf(
            R.string.hub_providers, R.string.hub_conversations, R.string.hub_extensions,
            R.string.hub_utilities, R.string.hub_general, R.string.hub_assistant,
            R.string.settings_safety, R.string.theta_about_section,
        ), hubSections.map { it.title })
        val matches = filterSettings("lookup") {
            if (it == R.string.hub_utilities || it == R.string.providers_title) "lookup" else ""
        }
        assertEquals(listOf(R.string.hub_providers, R.string.hub_utilities), matches.map { it.title })
        assertEquals(SettingsDestination.PROVIDERS, matches.first().entries.single().destination)
        assertEquals(hubSections[3].entries, matches.last().entries)
    }
}
