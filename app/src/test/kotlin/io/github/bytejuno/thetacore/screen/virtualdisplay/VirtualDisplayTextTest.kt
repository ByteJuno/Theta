package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.app.Application
import android.content.ClipData
import android.view.KeyEvent
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class VirtualDisplayTextTest {
    @Test fun emptyReplaceDeletesSelectionAndEmptyAppendOnlySubmitsWhenRequested() {
        for (mode in listOf("replace", "append")) for (submit in listOf(false, true)) {
            var editor = "existing text"; var selected = false; var submitted = false
            val keys = mutableListOf<Int>()
            executeVirtualDisplayText(buildJsonObject { put("text", ""); put("mode", mode); put("submit", submit) },
                { error("Empty input must not read or modify clipboard") }) { code, meta ->
                keys += code
                when (code) {
                    KeyEvent.KEYCODE_A -> { assertTrue(meta and KeyEvent.META_CTRL_ON != 0); selected = true }
                    KeyEvent.KEYCODE_DEL -> { assertTrue(selected); editor = ""; selected = false }
                    KeyEvent.KEYCODE_ENTER -> { submitted = true; assertFalse(selected) }
                    else -> fail("Unexpected key $code")
                }
            }
            assertEquals(if (mode == "replace") "" else "existing text", editor)
            assertEquals(submit, submitted)
            assertEquals((if (mode == "replace") listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_DEL) else emptyList()) +
                (if (submit) listOf(KeyEvent.KEYCODE_ENTER) else emptyList()), keys)
        }
    }

    @Test fun nonemptyTextVerifiesSensitiveClipboardBeforeSelectionPasteAndSubmit() {
        val events = mutableListOf<String>()
        val args = buildJsonObject { put("text", "秘密😀"); put("mode", "replace"); put("submit", true) }
        executeVirtualDisplayText(args, { clip ->
            events += "clipboard"
            assertTrue(clip.description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
            assertEquals("秘密😀", clip.getItemAt(0).text.toString()); clip
        }) { code, _ -> events += code.toString() }
        assertEquals(listOf("clipboard", "${KeyEvent.KEYCODE_A}", "${KeyEvent.KEYCODE_PASTE}", "${KeyEvent.KEYCODE_ENTER}"), events)
        events.clear()
        assertThrows(IllegalStateException::class.java) {
            executeVirtualDisplayText(args, { ClipData.newPlainText("other", "wrong") }) { code, _ -> events += code.toString() }
        }
        assertTrue(events.isEmpty())
    }
}
