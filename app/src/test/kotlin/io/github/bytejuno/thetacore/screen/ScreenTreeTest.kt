package io.github.bytejuno.thetacore.screen

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ScreenTreeTest {
    @Test fun xmlDropsNoiseRedactsPasswordsAndKeepsCoordinatesAndUnicode() {
        val tree = parseScreenXml("""<hierarchy>
            <node package="test.app" class="android.widget.Button" text="确定😀" bounds="[10,20][50,80]" clickable="true" />
            <node text="invisible" bounds="[0,0][20,20]" visible-to-user="false" />
            <node text="empty bounds" bounds="[0,0][0,20]" />
            <node class="android.view.View" bounds="[0,0][20,20]" />
            <node class="android.widget.EditText" text="secret" content-desc="password secret" password="true" bounds="[20,30][80,90]" />
        </hierarchy>""")
        assertEquals("test.app", tree["package"]!!.jsonPrimitive.content)
        val nodes = tree["nodes"]!!.jsonArray
        assertEquals(2, nodes.size)
        assertEquals("确定😀", nodes[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("[30,50]", nodes[0].jsonObject["center"].toString())
        assertEquals("Button", nodes[0].jsonObject["class"]!!.jsonPrimitive.content)
        assertFalse(tree.toString().contains("secret"))
        assertTrue(nodes[1].jsonObject["editable"]!!.jsonPrimitive.boolean)
    }
    @Test fun outputIsBoundedAndUnicodeTruncationDoesNotSplitSurrogates() {
        val nodes = (1..1000).map { ScreenNode("\u0001".repeat(180), "View", "😀中文".repeat(500), "\n".repeat(200),
            0, 0, 100, 100, true, true, false, false,
            resourceId = "app:id/" + "😀".repeat(100), checkable = true, checked = true, selected = true) }
        val result = compactScreenTree(nodes)
        assertTrue(result.toString().toByteArray().size <= SCREEN_TREE_BYTES)
        assertTrue(result["nodes"]!!.jsonArray.size <= SCREEN_NODE_LIMIT)
        assertTrue(result["truncated"]!!.jsonPrimitive.boolean)
        assertEquals("😀", shortScreenText("😀x", 1))
        assertThrows(IllegalArgumentException::class.java) { parseScreenXml("<!DOCTYPE a [<!ENTITY b SYSTEM 'file:///secret'>]><a/>") }
    }

    @Test fun xmlIncludesShortIdsAndExplicitUncheckedStateWithoutLeakingPasswords() {
        val tree = parseScreenXml("""<hierarchy>
            <node class="android.widget.Switch" resource-id="test.app:id/wifi" checkable="true" checked="false" bounds="[0,0][40,40]" />
            <node resource-id="test.app:id/choice" checkable="true" checked="true" selected="true" bounds="[0,40][40,80]" />
            <node resource-id="standalone" checked="true" selected="false" bounds="[0,80][40,120]" />
            <node class="android.widget.EditText" resource-id="test.app:id/password" text="secret" content-desc="secret hint" password="true" bounds="[0,120][40,160]" />
            <node selected="true" bounds="[0,160][40,200]" />
        </hierarchy>""")
        val nodes = tree["nodes"]!!.jsonArray.map { it.jsonObject }
        assertEquals(5, nodes.size)
        assertEquals("wifi", nodes[0]["resourceId"]!!.jsonPrimitive.content)
        assertFalse(nodes[0]["checked"]!!.jsonPrimitive.boolean); assertFalse(nodes[0].containsKey("selected"))
        assertTrue(nodes[1]["checked"]!!.jsonPrimitive.boolean); assertTrue(nodes[1]["selected"]!!.jsonPrimitive.boolean)
        assertEquals("standalone", nodes[2]["resourceId"]!!.jsonPrimitive.content)
        assertFalse(nodes[2].containsKey("checked")); assertFalse(nodes[2].containsKey("selected"))
        assertEquals("password", nodes[3]["resourceId"]!!.jsonPrimitive.content)
        assertFalse(tree.toString().contains("secret")); assertTrue(nodes[3]["password"]!!.jsonPrimitive.boolean)
        assertFalse(nodes[4].containsKey("resourceId")); assertFalse(nodes[4].containsKey("checked"))
    }

    @Test fun semanticOnlyNodesRespectExactNodeLimitAndUnicodeIdLimit() {
        val node = ScreenNode("app", "View", "", "", 0, 0, 10, 10, true, false, false, false,
            checkable = true)
        val exact = compactScreenTree(List(SCREEN_NODE_LIMIT) { node })
        assertEquals(SCREEN_NODE_LIMIT, exact["nodes"]!!.jsonArray.size)
        assertFalse(exact["truncated"]!!.jsonPrimitive.boolean)
        val overflow = compactScreenTree(List(SCREEN_NODE_LIMIT + 1) { node })
        assertEquals(SCREEN_NODE_LIMIT, overflow["nodes"]!!.jsonArray.size)
        assertTrue(overflow["truncated"]!!.jsonPrimitive.boolean)
        assertTrue(overflow.toString().toByteArray(Charsets.UTF_8).size <= SCREEN_TREE_BYTES)
        val item = compactScreenTree(listOf(node.copy(resourceId = "test.app:id/" + "😀".repeat(70))))["nodes"]!!.jsonArray.single().jsonObject
        assertEquals("😀".repeat(64), item["resourceId"]!!.jsonPrimitive.content)
        assertFalse(item["checked"]!!.jsonPrimitive.boolean)
        assertTrue(compactScreenTree(listOf(node.copy(visible = false)))["nodes"]!!.jsonArray.isEmpty())
    }
}
