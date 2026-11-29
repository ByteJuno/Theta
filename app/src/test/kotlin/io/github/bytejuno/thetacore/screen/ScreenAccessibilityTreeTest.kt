package io.github.bytejuno.thetacore.screen

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ScreenAccessibilityTreeTest {
    @Test fun memoryTreeReadsViewIdAndStatesWhileRedactingPasswordText() = runBlocking {
        val controller = Robolectric.buildService(ThetaAccessibilityService::class.java).create()
        val service = controller.get()
        val node = AccessibilityNodeInfo.obtain().apply {
            packageName = "test.app"
            className = "android.widget.Switch"
            viewIdResourceName = "test.app:id/" + "switch".repeat(20)
            setBoundsInScreen(Rect(10, 20, 50, 80))
            isVisibleToUser = true
            isCheckable = true
            isChecked = false
            isSelected = true
            isPassword = true
            text = "private password"
            contentDescription = "private hint"
        }
        try {
            shadowOf(service).setRootInActiveWindow(node)
            val reply = service.execute(ScreenAction("screen_ui_tree", buildJsonObject {}))
            assertFalse(reply.result.isError)
            val tree = reply.result.structured!!.jsonObject
            val item = tree["nodes"]!!.jsonArray.single().jsonObject
            assertEquals("switch".repeat(20).take(64), item["resourceId"]!!.jsonPrimitive.content)
            assertFalse(item["checked"]!!.jsonPrimitive.boolean)
            assertTrue(item["selected"]!!.jsonPrimitive.boolean)
            assertTrue(item["password"]!!.jsonPrimitive.boolean)
            assertEquals("[30,50]", item["center"].toString())
            assertFalse(tree.toString().contains("private"))
        } finally { controller.destroy() }
    }

    @Test fun missingActiveWindowAllowsRootFallback() = runBlocking {
        val controller = Robolectric.buildService(ThetaAccessibilityService::class.java).create()
        try {
            val reply = controller.get().execute(ScreenAction("screen_ui_tree", buildJsonObject {}))
            assertTrue(reply.unavailableBeforeStart)
            assertTrue(reply.result.isError)
        } finally { controller.destroy() }
    }
}
