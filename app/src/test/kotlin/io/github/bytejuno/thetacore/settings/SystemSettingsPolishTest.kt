package io.github.bytejuno.thetacore.settings

import android.app.Application
import android.app.LocaleManager
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.notification.*
import io.github.bytejuno.thetacore.overlay.FloatingProgressSettingsContent
import io.github.bytejuno.thetacore.remote.RemoteControlConfig
import io.github.bytejuno.thetacore.remote.RemoteControlUiState
import io.github.bytejuno.thetacore.root.RootPermissionState
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
import io.github.bytejuno.thetacore.ui.theme.thetaBrandScheme
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import io.github.bytejuno.thetacore.voice.*
import io.github.bytejuno.thetacore.web.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SystemSettingsPolishTest {
    @get:Rule val rule = createEmptyComposeRule()

    private fun screen(large: Boolean = false, content: @Composable () -> Unit, block: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, if (large) 1.6f else 1f)) {
                        MaterialTheme(colorScheme = thetaBrandScheme(large)) { content() }
                    }
                }
            })
            rule.waitForIdle()
            block(activity)
        } finally { controller.pause().stop().destroy() }
    }

    private fun capture(name: String) {
        System.getenv("THETA_SYSTEM_UI_EVIDENCE")?.let { dir ->
            File(dir, "$name.png").outputStream().use {
                check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
    }

    @Test @Config(qualifiers = "zh-rTW-w360dp-h720dp-mdpi")
    fun traditionalChatActionsUseTranslatedLabels() {
        screen(content = { AppLanguageSetting(false) }) { activity ->
            assertEquals("查看傳送時間", activity.getString(R.string.chat_controls_show_time))
            assertEquals("未記錄傳送時間", activity.getString(R.string.chat_controls_no_time))
            assertEquals("選取文字", activity.getString(R.string.chat_controls_select_text))
        }
    }

    @Test @Config(qualifiers = "zh-rTW-w360dp-h720dp-mdpi")
    fun traditionalRemoteControlDistinguishesLoopbackFromAllInterfaces() {
        var config by mutableStateOf(RemoteControlConfig(httpEnabled = true, port = 18790))
        screen(content = { ThetaTheme(systemDark = false) {
            RemoteControlSettingsContent(
                state = RemoteControlUiState(config, running = true, boundPort = 18790, lanIp = "192.168.10.22"),
                copiedNotice = false, back = {}, onUpdate = { config = it(config) }, onCopyMcpUrl = {},
            )
        } }) {
            val local = rule.onNodeWithText("僅允許本機連線（127.0.0.1）")
            val lan = rule.onNodeWithText("監聽所有網路介面（0.0.0.0）")
            local.performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("MCP 連線網址：http://127.0.0.1:18790/mcp").assertExists()
            capture("remote-local-zh-hant")
            local.performClick()
            lan.performScrollTo().assertIsDisplayed()
            assertEquals("0.0.0.0", config.bindHost)
            rule.onNodeWithText("MCP 連線網址：http://192.168.10.22:18790/mcp").assertExists()
            rule.onNodeWithText("Bearer 存取權杖（選填）").performScrollTo().assertIsDisplayed()
            capture("remote-lan-zh-hant")
            lan.performScrollTo().performClick()
            local.assertExists()
            assertEquals("127.0.0.1", config.bindHost)
        }
    }

    @Test @Config(qualifiers = "zh-rTW-w360dp-h720dp-mdpi")
    fun qwenRealtimeShowsRecognitionModelAndOptInProofreading() {
        var config by mutableStateOf(defaultInputConfig(VoiceEngineMode.QWEN_REALTIME))
        screen(content = { ThetaTheme(systemDark = false) {
            SettingsPage(uiStrings().get(R.string.live_qwen), {}) {
                RecognitionFields(config, true) { config = it }
            }
        } }) { activity ->
            rule.onNodeWithText("千問即時聽寫").assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.dictation_model)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.voice_asr_model)).assertDoesNotExist()
            rule.onNodeWithText(config.asrModel).assertIsDisplayed()
            val option = rule.onNodeWithText("聽寫後自動校對")
            option.performScrollTo().assertIsDisplayed().assertIsOff()
            rule.onNodeWithText("可能產生費用", substring = true).assertExists()
            capture("qwen-realtime-zh-hant")
            option.performClick().assertIsOn()
            assertTrue(config.autoProofread)
            assertFalse(config.reviewTranscript)
            assertFalse(config.stopOnSilence)
            option.performClick().assertIsOff()
        }
    }

    @Test fun followingSystemShowsResolvedEnglish() = language("English", false)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun followingSystemShowsResolvedChineseAtLargeFont() = language("简体中文", true)
    @Test @Config(qualifiers = "zh-rTW-w360dp-h640dp-mdpi")
    fun followsTraditionalChineseInTaiwan() = language("繁體中文", false)

    @Test @Config(qualifiers = "fr-w360dp-h640dp-mdpi")
    fun unsupportedSystemLanguageReportsActualEnglishFallback() = language("English", false)

    private fun language(expected: String, large: Boolean) {
        screen(large, { SettingsPage(uiStrings().get(R.string.language_title), {}) { AppLanguageSetting(false) } }) { activity ->
            val manager = activity.getSystemService(LocaleManager::class.java)
            assertTrue(manager.applicationLocales.isEmpty)
            rule.onNodeWithText(activity.getString(R.string.system_settings_active_language, expected)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.language_system)).assertIsSelected()
            capture("language-${activity.resources.configuration.locales[0].language}")
            rule.onNodeWithText(activity.getString(R.string.language_en)).performClick()
            assertEquals("en", manager.applicationLocales[0].language)
            manager.applicationLocales = LocaleList.getEmptyLocaleList()
        }
    }

    private class Output : SpeechOutput {
        var text = ""
        var rate = 0f
        var closes = 0
        lateinit var finished: (Boolean) -> Unit
        override fun speak(text: String, rate: Float, finished: (Boolean) -> Unit) {
            this.text = text; this.rate = rate; this.finished = finished
        }
        override fun close() { closes++ }
    }

    @Test fun voiceRatePreviewStopsOnRateChangeDisableAndExit() {
        var preference by mutableStateOf(VoicePreference())
        var visible by mutableStateOf(true)
        val engines = mutableListOf<Output>()
        screen(content = {
            if (visible) VoiceSettingsContent(preference, false, { preference = it(preference) }, {},
                { Output().also(engines::add) })
        }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            rule.onNodeWithText("1.0×").assertIsDisplayed()
            for (id in listOf(R.string.system_settings_voice_slow, R.string.system_settings_voice_standard, R.string.system_settings_voice_fast))
                node(id).assertIsDisplayed()
            node(R.string.system_settings_voice_preview).performClick()
            assertEquals(1f, engines.last().rate, 0f)
            assertEquals(activity.getString(R.string.system_settings_voice_sample), engines.last().text)
            rule.onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(100f, 50f..200f, 5)))
                .performSemanticsAction(SemanticsActions.SetProgress) { it(125f) }
            rule.onNodeWithText("1.25×").assertIsDisplayed()
            assertEquals(125, preference.ratePercent)
            assertEquals(1, engines.first().closes)
            node(R.string.system_settings_voice_preview).performClick()
            assertEquals(1.25f, engines.last().rate, 0f)
            node(R.string.voice_stop_read).performClick()
            assertEquals(1, engines.last().closes)
            node(R.string.system_settings_voice_preview).performClick()
            node(R.string.voice_enable).performClick()
            node(R.string.system_settings_voice_preview).assertIsNotEnabled()
            assertEquals(1, engines.last().closes)
            node(R.string.voice_enable).performClick()
            node(R.string.system_settings_voice_preview).performClick()
            rule.runOnIdle { visible = false }
            rule.waitForIdle()
            assertEquals(1, engines.last().closes)
            rule.runOnIdle { engines.last().finished(false) }
            node(R.string.system_settings_voice_unavailable).assertDoesNotExist()
        }
    }

    @Test fun missingEngineAndInitializationFailureShowFriendlyFeedback() {
        var missing = true
        val engine = Output()
        screen(content = { VoiceSettingsContent(VoicePreference(), false, {}, {}, {
            if (missing) throw IllegalStateException("No TTS engine") else engine
        }) }) { activity ->
            val preview = rule.onNodeWithText(activity.getString(R.string.system_settings_voice_preview))
            preview.performClick()
            rule.onNodeWithText(activity.getString(R.string.system_settings_voice_unavailable)).assertIsDisplayed()
            missing = false
            preview.performClick()
            rule.runOnIdle { engine.finished(false) }
            rule.onNodeWithText(activity.getString(R.string.system_settings_voice_unavailable)).assertIsDisplayed()
            assertEquals(1, engine.closes)
            capture("voice-unavailable-en")
        }
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun voiceControlsRemainReachableAtLargeFont() {
        screen(true, { VoiceSettingsContent(VoicePreference(ratePercent = 125), false, {}, {}, { Output() }) }) { activity ->
            rule.onNodeWithText("1.25×").assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.system_settings_voice_preview)).performScrollTo().assertIsDisplayed()
            capture("voice-zh-dark-large")
            rule.onNodeWithText(activity.getString(R.string.oss_title))
                .performScrollTo().assertIsDisplayed().performClick()
            rule.onNodeWithText(activity.getString(R.string.oss_notice)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.oss_bucket)).performScrollTo().assertIsDisplayed()
        }
    }

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun voiceSpeedLabelsDoNotOverlapAtMaximumFontSize() {
        screen(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                ThetaTheme(systemDark = false) {
                    VoiceSettingsContent(VoicePreference(), false, {}, {}, { Output() })
                }
            }
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.system_settings_voice_preview)).performScrollTo()
            val bounds = listOf(R.string.system_settings_voice_slow,
                R.string.system_settings_voice_standard, R.string.system_settings_voice_fast).map { id ->
                val node = rule.onNodeWithText(activity.getString(id), useUnmergedTree = true)
                node.assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                val layout = layouts.single()
                val origin = node.fetchSemanticsNode().positionInRoot
                (0 until layout.lineCount).map { line ->
                    Rect(origin.x + layout.getLineLeft(line), origin.y + layout.getLineTop(line),
                        origin.x + layout.getLineRight(line), origin.y + layout.getLineBottom(line))
                }
            }
            bounds.zipWithNext().forEach { (left, right) ->
                assertFalse("Adjacent speed labels overlap", left.any { a -> right.any(a::overlaps) })
            }
        }
    }

    @Test fun overlaySeparatesFeatureFromPermissionAndShowsThreeInstructions() = overlay(false)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun overlayInstructionsRemainReachableAtLargeFont() = overlay(true)

    private fun overlay(large: Boolean) {
        var enabled by mutableStateOf(true)
        var permission by mutableStateOf(false)
        var opens = 0
        screen(large, { FloatingProgressSettingsContent(enabled, permission, false, { enabled = it }, { opens++ }, {}) }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            node(R.string.system_settings_overlay_feature).assertIsDisplayed()
            node(R.string.system_settings_on).assertIsDisplayed()
            node(R.string.system_settings_not_granted).assertIsDisplayed()
            node(R.string.floating_progress_grant).performScrollTo().performClick()
            assertEquals(1, opens)
            capture("overlay-status-$large")
            for (id in listOf(R.string.system_settings_overlay_when, R.string.system_settings_overlay_return, R.string.system_settings_overlay_stop))
                node(id).performScrollTo().assertIsDisplayed()
            capture("overlay-instructions-$large")
            node(R.string.system_settings_overlay_feature).performScrollTo().performClick()
            node(R.string.system_settings_off).assertIsDisplayed()
            rule.runOnIdle { permission = true }
            node(R.string.system_settings_granted).performScrollTo().assertIsDisplayed()
            node(R.string.floating_progress_grant).assertDoesNotExist()
            assertFalse(enabled)
        }
    }

    @Test fun backgroundHelpStartsCollapsedAndFailureKeepsManualRoute() = background(false)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun backgroundHelpExpandsAtLargeFont() = background(true)

    private fun background(large: Boolean) {
        var failed by mutableStateOf(false)
        screen(large, { SettingsPage(uiStrings().get(R.string.background_title), {}) {
            BackgroundDiagnosticsContent(true, failed, true, { failed = true }, {})
        } }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            node(R.string.system_settings_background_exempt).assertIsDisplayed()
            node(R.string.background_vendor_hint).assertDoesNotExist()
            val help = node(R.string.system_settings_background_help)
            help.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, activity.getString(R.string.system_settings_collapsed)))
            capture("background-collapsed-$large")
            help.performClick()
            node(R.string.background_vendor_hint).performScrollTo().assertIsDisplayed()
            capture("background-expanded-$large")
            help.performScrollTo().performClick()
            node(R.string.background_vendor_hint).assertDoesNotExist()
            node(R.string.background_open_settings).performScrollTo().performClick()
            node(R.string.background_manual_path).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun searxngKeepsLabelAndExampleWhenEditing() = runBlocking {
        val directory = Files.createTempDirectory("system-settings-web").toFile()
        val job = SupervisorJob()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = WebSearchSettingsStore(directory, AesGcmSecretCipher("fixture") { key }, CoroutineScope(job + Dispatchers.IO))
        try {
            screen(content = { WebSearchSettingsScreen(store) {} }) { activity ->
                val selector = rule.onNodeWithText(activity.getString(R.string.batch_d_web_backend))
                val searx = rule.onNodeWithText(activity.getString(R.string.settings_web_searxng_short))
                rule.waitUntil { rule.onAllNodes(hasText(activity.getString(R.string.batch_d_web_backend)) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                searx.assertDoesNotExist()
                selector.performClick()
                searx.performClick()
                rule.onNode(hasSetTextAction()).performScrollTo().performTextInput("https://search.example.org/search")
                rule.onNodeWithText(activity.getString(R.string.web_endpoint)).assertIsDisplayed()
                rule.onNodeWithText(activity.getString(R.string.web_endpoint_hint)).assertIsDisplayed()
                capture("web-searxng-en")
                rule.onNodeWithText(activity.getString(R.string.web_save)).performScrollTo().performClick()
                rule.waitUntil { rule.onAllNodesWithText(activity.getString(R.string.web_saved)).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(SearchBackend.SEARXNG, runBlocking { store.read().value!!.backend })
            }
        } finally { job.cancelAndJoin(); directory.deleteRecursively() }
    }

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun optionalPermissionsRefreshWhileFiltered() = accessOverview(false)

    @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
    fun largeTypeKeepsTheStatusAndLinkReadable() = accessOverview(true)

    private fun accessOverview(large: Boolean) {
        var access by mutableStateOf(mapOf(DeviceAccess.MICROPHONE to true, DeviceAccess.OVERLAY to true,
            DeviceAccess.NOTIFICATIONS to false, DeviceAccess.BATTERY to false))
        val opened = mutableListOf<DeviceAccess>()
        screen(large, { ThetaTheme(systemDark = !large) {
            SettingsPage(uiStrings().get(R.string.device_permissions_title), {}) {
                DeviceAccessOverview(access) { opened += it }
            }
        } }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            rule.mainClock.advanceTimeBy(600)
            capture(if (large) "access-en-large" else "access-zh-dark")
            node(R.string.device_access_filter).performClick()
            node(R.string.device_access_microphone).assertDoesNotExist()
            node(R.string.device_overlay_open).assertDoesNotExist()
            node(R.string.device_access_unknown).assertExists()
            for (item in listOf(DeviceAccess.ASSISTANT, DeviceAccess.NOTIFICATIONS, DeviceAccess.BATTERY)) {
                node(item.title).performScrollTo().assertIsDisplayed().performClick()
                assertEquals(item, opened.last())
                rule.runOnIdle { access = access + (item to true) }
                node(item.title).assertDoesNotExist()
            }
            node(R.string.device_access_all_ready).assertIsDisplayed()
            node(R.string.device_access_filter).performClick()
            node(R.string.device_access_microphone).performScrollTo().assertIsDisplayed()
        }
    }

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun taskChannelControlsDistinguishAppSwitchFromTheFiveIndependentChannels() {
        var status by mutableStateOf(DeliveryStatus(true, mapOf(TaskChannel.RUNNING to DeliveryState.LOW,
            TaskChannel.RESULTS to DeliveryState.OFF, TaskChannel.QUIET to DeliveryState.NEW,
            TaskChannel.ATTENTION to DeliveryState.ON, TaskChannel.SCHEDULES to DeliveryState.GROUP), DeliveryState.ON))
        val opened = mutableListOf<TaskChannel?>()
        screen(false, { ThetaTheme(systemDark = true) {
            SettingsPage(uiStrings().get(R.string.delivery_title), {}) {
                NotificationDeliverySettings(status) { opened += it; it != TaskChannel.SCHEDULES }
            }
        } }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            node(R.string.delivery_low).assertExists()
            node(R.string.delivery_new).assertExists()
            node(R.string.delivery_off).assertExists()
            node(R.string.delivery_group).assertExists()
            node(R.string.delivery_live).assertIsDisplayed()
            capture("delivery-zh")
            for (item in TaskChannel.entries) {
                node(item.title).performScrollTo().performClick()
                assertEquals(item, opened.last())
            }
            node(R.string.device_settings_failed).performScrollTo().assertIsDisplayed()
            rule.runOnIdle { status = status.copy(app = false) }
            node(R.string.delivery_low).assertDoesNotExist()
            node(R.string.chat_task_channel).performScrollTo().performClick()
            assertNull(opened.last())
            node(R.string.device_settings_failed).assertDoesNotExist()
            capture("delivery-app-off")
        }
    }

    @Test fun returningToSearchDiscardsTheLastPermissionCategory() {
        val navigation = SettingsNavigator(SettingsNavigation().open(SettingsDestination.HOME))
        val query = mutableStateOf("Shizuku")
        screen(false, { ThetaTheme(systemDark = false) {
            SettingsRouteMotion(navigation.navigation) { page ->
                if (page == SettingsDestination.HOME) SettingsHome(navigation::open, navigation::back, search = query)
                else DevicePermissionsContent(DevicePermissionsStatus(false, false), RootPermissionState(), false,
                    navigation::back, {}, {}, {}, initialSection = deviceSectionFor(query.value),
                    virtualDisplayContent = { androidx.compose.material3.Text(uiStrings().get(R.string.virtual_shizuku_missing)) })
            }
        } }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun settle() { rule.mainClock.advanceTimeBy(700); rule.waitForIdle() }
            node(R.string.access_virtual).performClick()
            settle()
            node(R.string.virtual_shizuku_missing).assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.settings_back)).performClick()
            settle()
            rule.runOnIdle { query.value = "Root" }
            node(R.string.access_control).performClick()
            settle()
            node(R.string.device_root_check).performScrollTo().assertIsDisplayed()
            node(R.string.virtual_shizuku_missing).assertDoesNotExist()
        }
    }

    @Test @Config(qualifiers = "zh-w360dp-h760dp-mdpi")
    fun categoryMenuOpensOnlyTheSelectedGroupWithoutRequestingPermission() {
        var requests = 0
        screen(false, { ThetaTheme(systemDark = true) {
            DevicePermissionsContent(DevicePermissionsStatus(false, false), RootPermissionState(), false,
                {}, { requests++ }, { requests++ }, { requests++ }, initialSection = DeviceSection.VIRTUAL,
                virtualDisplayContent = { androidx.compose.material3.Text(uiStrings().get(R.string.virtual_shizuku_missing)) })
        } }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun menu() {
                rule.onNodeWithContentDescription(activity.getString(R.string.access_directory)).performClick()
                rule.mainClock.advanceTimeBy(700)
            }
            node(R.string.virtual_shizuku_missing).assertIsDisplayed()
            node(R.string.device_root_check).assertDoesNotExist()
            menu()
            node(R.string.access_control).performScrollTo().performClick()
            rule.mainClock.advanceTimeBy(700)
            node(R.string.device_root_check).performScrollTo().assertIsDisplayed()
            node(R.string.virtual_shizuku_missing).assertDoesNotExist()
            menu()
            node(R.string.access_all).performScrollTo().performClick()
            rule.mainClock.advanceTimeBy(700)
            node(R.string.device_overlay_open).assertIsDisplayed()
            node(R.string.virtual_shizuku_missing).performScrollTo().assertIsDisplayed()
            assertEquals(0, requests)
        }
    }

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun permissionCardsDistinguishLocalActionsFromExternalSettings() {
        var root = 0; var external = 0
        screen(true, { DevicePermissionsContent(DevicePermissionsStatus(false, true), RootPermissionState(), false,
            {}, { root++ }, { external++ }, { external++ }, notificationContent = {
                NotificationPermissionContent(NotificationAccessState(), false, null, { external++ }, {}, {})
            }, accessibilityContent = {
                AccessibilityEnhancementContent(false, false, false, false, null, "adb fixture", {}, {}, {})
            }) }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            node(R.string.device_root_check).performScrollTo().performClick()
            assertEquals(1, root); assertEquals(0, external)
            capture("permissions-root-zh-dark-large")
            for (id in listOf(R.string.device_accessibility_open, R.string.device_overlay_open, R.string.notification_open_settings)) {
                val button = node(id).performScrollTo()
                button.assert(hasContentDescription(activity.getString(R.string.system_settings_external)))
                button.performClick()
            }
            assertEquals(3, external)
            capture("permissions-notifications-zh-dark-large")
        }
    }
}
