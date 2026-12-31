package io.github.bytejuno.thetacore.web

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ReaderFormatEditorTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun onlyCustomReadingOffersDirectBodiesAndSwitchingBackKeepsJsonFields() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val draft = mutableStateOf(WebProfile(WebService.CUSTOM, "https://web.test/", textPath = "doc.body"))
            val fetch = mutableStateOf(true)
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    ThetaTheme(systemDark = false) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            WebProfileEditor(draft.value, null, fetch.value, true, false, {}, { draft.value = it })
                        }
                    }
                }
            })
            fun label(id: Int) = compose.onNodeWithText(activity.getString(id))
            label(R.string.web_response_mapping).performScrollTo().performClick()
            compose.onNodeWithText("doc.body").assertExists()
            label(R.string.web_reader_html).performScrollTo().performClick()
            compose.onNodeWithText("doc.body").assertDoesNotExist()
            assertEquals(ReaderFormat.HTML, draft.value.readerFormat)
            label(R.string.web_test_tools).performScrollTo().performClick()
            label(R.string.web_sample_body).assertExists()
            compose.onAllNodes(hasSetTextAction()).onLast().performScrollTo().performTextInput("<main>Visible<script>secret</script></main>")
            label(R.string.web_sample_result).performScrollTo().performClick()
            compose.onNodeWithText("Visible").assertExists()
            label(R.string.web_reader_text).performScrollTo().performClick()
            compose.onNodeWithText("Visible").assertDoesNotExist()
            label(R.string.web_reader_json).performScrollTo().performClick()
            label(R.string.web_response_mapping).performScrollTo().performClick()
            compose.onNodeWithText("doc.body").assertExists()
            compose.runOnIdle { fetch.value = false }
            label(R.string.web_reader_format).assertDoesNotExist()
            compose.runOnIdle { draft.value = WebProfile(WebService.DEEPSEEK); fetch.value = true }
            label(R.string.web_reader_format).assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
