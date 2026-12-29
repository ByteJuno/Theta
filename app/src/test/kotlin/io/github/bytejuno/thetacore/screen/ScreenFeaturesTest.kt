package io.github.bytejuno.thetacore.screen

import android.app.Application
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ScreenFeaturesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val features by lazy { ScreenFeatures(app) }
    private val pkg = "com.example.shop"
    private val button = ScreenNode(pkg, "Button", "设置", "", 20, 30, 200, 70,
        visible = true, clickable = true, editable = false, scrollable = false)
    private var nodes = listOf(button)
    private val taps = mutableListOf<Int>()
    private var approved = true
    private var approvals = 0
    private val env = ToolEnv("run", "session", "call", false, { _, _ -> }, { _, risk ->
        assertEquals(ToolRisk.DEVICE_CONTROL, risk)
        approvals++
        approved
    })
    private val backend = object : ScreenControlBackend {
        override val ready = true
        override suspend fun execute(action: ScreenAction): ScreenReply {
            assertEquals("screen_tap_element", action.name)
            taps += action.number("y")
            nodes = listOf(button.copy(text = "应用管理"))
            return ScreenReply(ToolResult(effect = ToolEffect.APPLIED))
        }
    }
    private val controller = ScreenController(backend, backend, { "offline" },
        afterActionPolicy = object : ScreenAfterActionPolicy {
            override fun settleDelayMs(actionName: String) = 0L
        },
        treeCollector = { compactScreenTreeWithNodes(nodes, maxNodes = it) })
    private val tool by lazy { ScreenTool("screen_actions", controller, features) }
    private val first = buildJsonObject {
        put("action", "screen_wait"); put("waitForPackage", pkg); put("timeoutMs", 500)
    }
    private val tap = buildJsonObject { put("action", "screen_tap_text"); put("label", "设置") }
    private val last = buildJsonObject {
        put("action", "screen_wait"); put("waitForText", "应用管理"); put("timeoutMs", 500)
    }
    private fun save(step: JsonObject = tap, expect: JsonObject = last) = buildJsonObject {
        put("saveAs", "打开设置")
        put("steps", JsonArray(listOf(first, step, expect)))
    }
    private val play = buildJsonObject { put("replay", "打开设置") }

    @Test fun settingsDefaultOffAndModelOnlyOverridesExplicitMainChatRequests() {
        assertFalse(features.ocrEnabled())
        assertFalse(features.skillsEnabled())
        features.enableOcr(true)
        assertTrue(ScreenFeatures(app).ocrEnabled())
        val fast = QuickModelChoice(ModelRef("provider", "fast"), "low")
        val store = QuickChatModels(app, "screen_task_model")
        store.update { fast }
        assertEquals(fast, QuickChatModels(app, "screen_task_model").choice.value)
        assertEquals(QuickModelChoice(), QuickChatModels(app).choice.value)
        for (text in listOf("打开设置", "/screen", "/screen   ", "/screenshots test", "try /screen go")) {
            assertNull(fast.forScreenTask(text, false))
        }
        val request = "  /screen 打开设置"
        assertNull(fast.forScreenTask(request, true))
        assertNull(QuickModelChoice().forScreenTask(request, false))
        assertEquals(fast, fast.forScreenTask(request, false))
        assertNull(fast.catalog(ProviderCatalog()).quickRoute())
    }

    @Test fun saveReplayRelocatesThenForgetIsPerChatAndRequiresApproval() = runBlocking {
        assertTrue(tool.call(save(), env).isError)
        features.enableSkills(true)
        val unattended = ToolEnv("run", "session", "c", true, { _, _ -> }, { _, _ -> true })
        assertTrue(tool.call(save(), unattended).isError)
        approved = false
        assertTrue(tool.call(save(), env).isError)
        assertTrue(taps.isEmpty())
        approved = true
        val saved = tool.call(save(), env)
        assertEquals(JsonPrimitive(true), saved.structured!!.jsonObject["skillSaved"])
        assertEquals(listOf(50), taps)
        assertTrue(tool.call(save(), env).isError)
        assertTrue(tool.call(play, unattended).isError)
        assertNull(features.load("other", "打开设置"))
        assertEquals(listOf("打开设置"), ScreenFeatures(app).names("session"))
        val list = ScreenTool("screen_observe", controller, features).call(buildJsonObject { put("listSkills", true) }, env)
        assertEquals(JsonPrimitive("打开设置"), list.structured!!.jsonObject.getValue("skills").jsonArray.single())
        nodes = listOf(button.copy(top = 230, bottom = 270))
        assertFalse(tool.call(play, env).isError)
        assertEquals(listOf(50, 250), taps)
        val forget = buildJsonObject { put("forget", "打开设置") }
        approved = false
        assertTrue(tool.call(forget, env).isError)
        assertTrue(tool.call(play, env).isError)
        approved = true
        assertFalse(tool.call(forget, env).isError)
        assertTrue(tool.call(play, env).isError)
        assertTrue(features.names("session").isEmpty())
        assertEquals(6, approvals)
    }

    @Test fun directScreenBridgeHasNoChatSkillStoreEvenWithAnAllowingHook() = runBlocking {
        features.enableSkills(true)
        val direct = ScreenRuntime.tools(app).single { it.id == "screen_actions" }
        assertTrue(direct.call(save(), env).isError)
        assertEquals(0, approvals)
        assertTrue(features.names("session").isEmpty())
    }

    @Test fun skillCannotStoreCoordinatesOldIndexesInputOrMissingExpectations() {
        features.enableSkills(true)
        for (args in listOf(
            save(buildJsonObject { put("action", "screen_tap"); put("x", 1); put("y", 2) }),
            save(buildJsonObject { put("action", "screen_input_text"); put("text", "secret") }),
            save(buildJsonObject { put("action", "screen_scroll"); put("direction", "down")
                put("observationId", "obs_1"); put("index", 1) }),
            save(expect = first),
            save(expect = JsonObject(last + ("waitForPackage" to JsonPrimitive("other.app")))),
            JsonObject(save() + play),
        )) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { tool.call(args, env) } }
        }
        assertEquals(0, approvals)
        assertTrue(taps.isEmpty())
        assertTrue(features.names("session").isEmpty())
    }

    @Test fun replayFailsClosedOnDuplicateLabelsWrongAppOrPasswordAndClearsWhenDisabled() = runBlocking {
        features.enableSkills(true)
        assertFalse(tool.call(save(), env).isError)
        for (page in listOf(listOf(button, button.copy(top = 140, bottom = 180)),
            listOf(button.copy(packageName = "other.app")), listOf(button.copy(password = true)))) {
            nodes = page
            assertTrue(tool.call(play, env).isError)
        }
        assertEquals(listOf(50), taps)
        features.enableSkills(false)
        features.enableSkills(true)
        assertTrue(features.names("session").isEmpty())
    }

    @Test fun substringOfExpectedResultCannotSaveAFlow() = runBlocking {
        features.enableSkills(true)
        val result = tool.call(save(expect = JsonObject(last + ("waitForText" to JsonPrimitive("应用")))), env)
        assertTrue(result.isError)
        assertEquals(ToolEffect.APPLIED, result.effect)
        assertTrue(features.names("session").isEmpty())
    }
}
