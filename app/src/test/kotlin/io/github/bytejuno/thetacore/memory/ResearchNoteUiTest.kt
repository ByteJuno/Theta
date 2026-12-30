package io.github.bytejuno.thetacore.memory

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ResearchNoteUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun detailShowsLocalTextAndRequiresActionBeforeExport() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            val note = ResearchNote("trip", "Rail options", "Local timetable", "Holiday", 1)
            val actions = mutableListOf<String>()
            activity.setContentView(view)
            view.setContent {
                MaterialTheme {
                    ResearchDetail(note, { actions.add("close") }, { actions.add("remove") },
                        { actions.add("export") }, { actions.add("workspace") })
                }
            }
            rule.onNodeWithText(note.title).assertIsDisplayed()
            rule.onNodeWithText(note.content).assertIsDisplayed()
            rule.runOnIdle { assertTrue(actions.isEmpty()) }
            rule.onNodeWithText(activity.getString(R.string.research_export)).performClick()
            rule.runOnIdle { assertEquals(listOf("export"), actions) }
        } finally { controller.pause().stop().destroy() }
    }
}
