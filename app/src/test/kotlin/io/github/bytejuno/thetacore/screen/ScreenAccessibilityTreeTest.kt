package io.github.bytejuno.thetacore.screen

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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

    @Test fun traversesOwnAppActivityTreeWhenThetaIsForeground() = runBlocking {
        val controller = Robolectric.buildService(ThetaAccessibilityService::class.java).create()
        val service = controller.get()
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = service.packageName
            className = "android.widget.FrameLayout"
            setBoundsInScreen(Rect(0, 0, 1272, 2772))
            isVisibleToUser = true
        }
        val title = AccessibilityNodeInfo.obtain().apply {
            packageName = service.packageName
            className = "android.widget.TextView"
            text = "设置"
            setBoundsInScreen(Rect(48, 120, 400, 220))
            isVisibleToUser = true
        }
        val item = AccessibilityNodeInfo.obtain().apply {
            packageName = service.packageName
            className = "android.view.View"
            text = "审批模式"
            setBoundsInScreen(Rect(48, 300, 1200, 460))
            isVisibleToUser = true
            isClickable = true
        }
        shadowOf(root).addChild(title)
        shadowOf(root).addChild(item)
        try {
            shadowOf(service).setRootInActiveWindow(root)
            val reply = service.execute(ScreenAction("screen_ui_tree", buildJsonObject {}))
            assertFalse(reply.result.isError)
            val tree = reply.result.structured!!.jsonObject
            assertEquals(service.packageName, tree["package"]!!.jsonPrimitive.content)
            val texts = tree["nodes"]!!.jsonArray.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }
            assertEquals(listOf("设置", "审批模式"), texts)
        } finally { controller.destroy() }
    }

    @Test fun skipsEmbeddedOwnPackageSubtreeInsideThirdPartyApp() = runBlocking {
        val controller = Robolectric.buildService(ThetaAccessibilityService::class.java).create()
        val service = controller.get()
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.thirdparty.app"
            className = "android.widget.FrameLayout"
            setBoundsInScreen(Rect(0, 0, 1080, 2400))
            isVisibleToUser = true
        }
        val appButton = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.thirdparty.app"
            className = "android.widget.Button"
            text = "Continue"
            setBoundsInScreen(Rect(100, 1000, 980, 1140))
            isVisibleToUser = true
            isClickable = true
        }
        val ownSubtree = AccessibilityNodeInfo.obtain().apply {
            packageName = service.packageName
            className = "android.widget.TextView"
            text = "思考中..."
            setBoundsInScreen(Rect(300, 100, 780, 220))
            isVisibleToUser = true
        }
        shadowOf(root).addChild(appButton)
        shadowOf(root).addChild(ownSubtree)
        try {
            shadowOf(service).setRootInActiveWindow(root)
            val reply = service.execute(ScreenAction("screen_ui_tree", buildJsonObject {}))
            assertFalse(reply.result.isError)
            val tree = reply.result.structured!!.jsonObject
            val texts = tree["nodes"]!!.jsonArray.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }
            assertEquals(listOf("Continue"), texts)
        } finally { controller.destroy() }
    }

    @Test fun skipsOwnAccessibilityOverlayWindowAndFallsBackToAppWindow() = runBlocking {
        val controller = Robolectric.buildService(ThetaAccessibilityService::class.java).create()
        val service = controller.get()
        val overlayWindow = AccessibilityWindowInfo.obtain().apply {
            shadowOf(this).setType(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)
            shadowOf(this).setActive(true)
            shadowOf(this).setLayer(100)
        }
        val overlayRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = service.packageName
            className = "android.widget.LinearLayout"
            text = "思考中..."
            setBoundsInScreen(Rect(300, 100, 800, 240))
            isVisibleToUser = true
        }
        shadowOf(overlayWindow).setRoot(overlayRoot)
        val appOverlayWindow = AccessibilityWindowInfo.obtain().apply {
            shadowOf(this).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
            shadowOf(this).setTitle(service.getString(io.github.bytejuno.thetacore.R.string.floating_progress_title))
            shadowOf(this).setActive(true)
            shadowOf(this).setLayer(90)
        }
        val appOverlayRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = service.packageName
            className = "android.widget.LinearLayout"
            text = "停止"
            setBoundsInScreen(Rect(300, 100, 800, 240))
            isVisibleToUser = true
        }
        shadowOf(appOverlayWindow).setRoot(appOverlayRoot)
        val appWindow = AccessibilityWindowInfo.obtain().apply {
            shadowOf(this).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
            shadowOf(this).setActive(true)
            shadowOf(this).setTitle("Theta")
            shadowOf(this).setLayer(10)
        }
        val appRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = service.packageName
            className = "android.widget.FrameLayout"
            setBoundsInScreen(Rect(0, 0, 1272, 2772))
            isVisibleToUser = true
        }
        val appHeading = AccessibilityNodeInfo.obtain().apply {
            packageName = service.packageName
            className = "android.widget.TextView"
            text = "外观与主题"
            setBoundsInScreen(Rect(48, 120, 500, 220))
            isVisibleToUser = true
        }
        shadowOf(appRoot).addChild(appHeading)
        shadowOf(appWindow).setRoot(appRoot)
        try {
            assertTrue(service.isOwnOverlayWindow(overlayWindow, service.packageName))
            assertTrue(service.isOwnOverlayWindow(appOverlayWindow, service.packageName))
            assertFalse(service.isOwnOverlayWindow(appWindow, service.packageName))
            shadowOf(service).setWindows(listOf(overlayWindow, appOverlayWindow, appWindow))
            val reply = service.execute(ScreenAction("screen_ui_tree", buildJsonObject {}))
            assertFalse(reply.result.isError)
            val tree = reply.result.structured!!.jsonObject
            val texts = tree["nodes"]!!.jsonArray.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }
            assertEquals(listOf("外观与主题"), texts)
        } finally { controller.destroy() }
    }
}
