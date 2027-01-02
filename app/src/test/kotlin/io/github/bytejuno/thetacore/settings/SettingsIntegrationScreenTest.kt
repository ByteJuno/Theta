package io.github.bytejuno.thetacore.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.ui.theme.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.DataSkill
import io.github.bytejuno.thetacore.plugin.PluginPromptData
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.root.*
import io.github.bytejuno.thetacore.storage.AesGcmSecretCipher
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
import java.nio.file.Files
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class SettingsIntegrationScreenTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun screen(fontScale: Float = 1f, dark: Boolean = false, style: UiStyle? = null, content: @Composable () -> Unit,
        block: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            if (style != null) runBlocking {
                themePreferenceStore(activity).setUiStyle(style)
                themePreferenceStore(activity).setEnableBlur(false)
            }
            var rendered = style == null
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                        if (style == null) MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) { content() }
                        else ThetaTheme(systemDark = dark) {
                            if (LocalThetaThemeTokens.current.uiStyle == style) {
                                SideEffect { rendered = true }
                                content()
                            }
                        }
                    }
                }
            })
            rule.waitUntil(5000) { rendered }; rule.waitForIdle(); block(activity)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun aboutShowsVersionAndCopiesOnlyBuildInformation() {
        screen(content = { AboutThetaScreen {} }) { activity ->
            val build = io.github.bytejuno.thetacore.BuildConfig.VERSION_NAME
            rule.onNodeWithText(build).assertExists()
            rule.onNodeWithText(activity.getString(R.string.theta_build_copy)).performScrollTo().performClick()
            val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
            val report = requireNotNull(clipboard).primaryClip!!.getItemAt(0).text.toString()
            assertTrue(report.contains(build))
            assertTrue(report.contains(activity.getString(R.string.theta_build_revision)))
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun settingsHomeRendersSeparatedRowsAtLargeFont() {
        screen(fontScale = 1.6f, dark = true, content = { SettingsHome({}, {}) }) { activity ->
            val first = rule.onNodeWithText(activity.getString(R.string.providers_title))
            val second = rule.onNodeWithText(activity.getString(R.string.usage_title))
            val third = rule.onNodeWithText(activity.getString(R.string.titles_page))
            val fourth = rule.onNodeWithText(activity.getString(R.string.prediction_title))
            val fifth = rule.onNodeWithText(activity.getString(R.string.memory_title))
            listOf(first to second, third to fourth, fourth to fifth).forEach { (above, below) ->
                below.performScrollTo().assertIsDisplayed()
                val gap = below.fetchSemanticsNode().boundsInRoot.top - above.fetchSemanticsNode().boundsInRoot.bottom
                assertEquals(2f, gap, .1f)
            }
            first.performScrollTo()
            System.getenv("THETA_UI_EVIDENCE")?.let { dir ->
                java.io.File(dir, "settings-home-zh-dark-large.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        }
    }

    @Test fun hyperSkillsSeparateEmptyAndFailedStates() = checkSkills(UiStyle.HYPER)
    @Test fun materialSkillsSeparateEmptyAndFailedStates() = checkSkills(UiStyle.MATERIAL3)

    private fun checkSkills(style: UiStyle) {
        var data by mutableStateOf(PluginPromptData())
        var open = false
        screen(style = style, content = {
            SkillsSettingsContent(data, false, false, {}, { open = true }) {}
        }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            node(R.string.settings_skills_empty).assertExists()
            node(R.string.settings_skills).assertDoesNotExist()
            node(R.string.settings_skills_detail).assertDoesNotExist()
            rule.runOnIdle { data = PluginPromptData(errors = listOf("broken")) }
            node(R.string.skills_failed).assertExists()
            node(R.string.settings_skills_empty).assertDoesNotExist()
            rule.runOnIdle { data = PluginPromptData(skills = listOf(
                DataSkill("local.notes/write", "Write", "Write"), DataSkill("local.read/read", "Read", "Read notes"))) }
            node(R.string.skills_failed).assertDoesNotExist()
            rule.onAllNodesWithText("Write").assertCountEquals(1)
            rule.onNodeWithText("local.notes").assertExists()
            rule.onNodeWithText("Read notes").assertExists()
            node(R.string.settings_open_extensions).performScrollTo().performClick()
            assertTrue(open)
        }
    }

    @Test fun modelFailureShowsRetryWithoutImplyingTheChatModelIsInUse() {
        var retries = 0
        screen(content = {
            TaskModelCard("Model", null, true, false, null, null, {}, { retries++ },
                onModel = { _, _ -> }, onReasoning = {})
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.subagents_load_failed)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.subagents_follow)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.subagents_retry)).performClick()
            assertEquals(1, retries)
        }
    }

    @Test fun emptyPersonasShowExtensionsAndIndependentRunNotice() {
        var opened = false
        var enabled by mutableStateOf(false)
        screen(content = {
            PersonaSettingsContent(ChatPersonaState(busy = false), enabled,
                back = {}, onPlugins = { opened = true }, reload = {}, select = {}, onCharacters = {})
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.settings_persona_busy)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.settings_open_extensions)).performScrollTo().performClick()
            assertTrue(opened)
            rule.runOnIdle { enabled = true }
            rule.onNodeWithText(activity.getString(R.string.settings_persona_busy)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.settings_personas_empty_title)).assertExists()
        }
    }

    @Test fun toolRuleSummaryExpandsAndSavesMinimumRisk() {
        val tool = FrozenDefinition("host/clock", "clock", "Clock", "", "{}", Risk.READ, Source.FIRST_PARTY,
            "host", "1", 1, true, null, true, null)
        var settings by mutableStateOf(ChatApprovalSettings())
        screen(content = {
            ToolsPage("Tools", {}, actions = {}) {
                ToolRulesContent(ToolApprovalSnapshot(listOf(tool), emptyList(), hasRevocableGrants = false), settings, false, {}, { _, _ -> },
                    { key, risk -> settings = settings.copy(riskOverrides = mapOf(key to requireNotNull(risk))) })
            }
        }) { activity ->
            val displayName = activity.getString(R.string.chat_builtin_clock)
            rule.onNodeWithText(activity.getString(R.string.tool_rules_revoke_all)).assertDoesNotExist()
            val detail = rule.onNodeWithText(activity.getString(R.string.tool_rules_minimum_risk))
            detail.assertDoesNotExist()
            rule.onNodeWithText(displayName).performScrollTo().performClick()
            detail.performScrollTo().assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.tool_rules_risk_write)).performScrollTo().performClick()
            assertEquals(Risk.WRITE, settings.riskOverrides[tool.toolKey])
            rule.onNodeWithText(displayName).performScrollTo().performClick()
            detail.assertDoesNotExist()
            rule.onNode(hasText(displayName) and hasText(activity.getString(R.string.tool_rules_risk_write))).assertExists()
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun previewRendersActivePaletteAndCompletedTask() {
        var dark by mutableStateOf(false)
        screen(content = {
            val scheme = thetaBrandScheme(dark)
            MaterialTheme(colorScheme = scheme) {
                CompositionLocalProvider(LocalThetaThemeTokens provides thetaTokens(scheme).copy(
                    uiStyle = if (dark) UiStyle.HYPER else UiStyle.MATERIAL3)) { ThemeChatPreview() }
            }
        }) { activity ->
            for (night in listOf(false, true)) {
                rule.runOnIdle { dark = night }
                rule.onNodeWithText(activity.getString(R.string.chat_tool_complete)).assertIsDisplayed()
                val reply = rule.onNodeWithText(activity.getString(R.string.settings_preview_reply)).assertIsDisplayed()
                val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val scheme = thetaBrandScheme(night)
                assertFalse(pixels.any { it == scheme.errorContainer.toArgb() })
                val tokens = thetaTokens(scheme)
                assertTrue(pixels.count { it == tokens.userBubbleContainer.toArgb() } >= 100)
                // Sample the glyphs inside the reply. Antialiased text has much less
                // solid fill than the large bubble background.
                val text = reply.captureToImage().asAndroidBitmap()
                val glyphs = IntArray(text.width * text.height)
                text.getPixels(glyphs, 0, text.width, 0, 0, text.width, text.height)
                assertTrue(glyphs.any { it == tokens.assistantText.toArgb() })
                System.getenv("THETA_UI_EVIDENCE")?.let { dir ->
                    java.io.File(dir, "settings-preview-$night.png").outputStream().use {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                }
            }
        }
    }

    @Test fun hyperSwitchesExposeOneActionPerControlAndRespectDisabledState() {
        var checked by mutableStateOf(false)
        screen(content = {
            val tokens = LocalThetaThemeTokens.current.copy(uiStyle = UiStyle.HYPER)
            CompositionLocalProvider(LocalThetaThemeTokens provides tokens) {
                SettingsPage("Controls", {}) {
                    ThetaSwitch(checked, { checked = it })
                    SettingsSwitchRow("Mirror", checked, {}, enabled = false)
                    SettingsRadioRow("Selected", true) {}
                }
            }
        }) { _ ->
            val switches = SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role,
                androidx.compose.ui.semantics.Role.Switch)
            rule.onAllNodes(switches).assertCountEquals(2)
            val toggle = rule.onNode(switches and isEnabled())
            toggle.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).assertIsOff().performClick()
            toggle.assertIsOn()
            rule.onNodeWithText("Mirror").assertIsNotEnabled().assertIsOn()
            rule.onNodeWithText("Selected").assertIsSelected().assert(SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.RadioButton))
        }
    }

    @Test fun englishUiCanFindChineseTitlesAndOpensTheMatchingDeviceGroup() {
        val query = mutableStateOf("")
        val navigator = SettingsNavigator(SettingsNavigation().open(SettingsDestination.HOME))
        screen(content = {
            when (navigator.navigation.current) {
                SettingsDestination.HOME -> SettingsHome(navigator::open, navigator::back, search = query)
                else -> DevicePermissionsContent(DevicePermissionsStatus(false, false), RootPermissionState(), false,
                    navigator::back, {}, {}, {}, initialSection = deviceSectionFor(query.value))
            }
        }) { activity ->
            val input = rule.onNode(hasSetTextAction())
            for (title in listOf("應用語言", "应用语言")) {
                input.performTextReplacement(title)
                rule.onNodeWithText(activity.getString(R.string.language_title)).assertIsDisplayed()
                rule.onNodeWithText(activity.getString(R.string.providers_title)).assertDoesNotExist()
            }
            input.performTextReplacement("螢幕逾時")
            rule.onNodeWithText(activity.getString(R.string.access_control)).performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.device_settings_title)).performScrollTo().assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.device_settings_hint)).performScrollTo().assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.device_accessibility_title)).assertDoesNotExist()
        }
    }

    @Test fun hyperSearchKeepsOneClearActionAndNoRedundantTitles() = compactSearch(UiStyle.HYPER)
    @Test fun materialSearchKeepsOneClearActionAndNoRedundantTitles() = compactSearch(UiStyle.MATERIAL3)

    private fun compactSearch(style: UiStyle) {
        screen(style = style, content = { SettingsHome({}, {}, summaries = mapOf(SettingsDestination.MEMORY to "12 entries")) }) { activity ->
            fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
            node(R.string.theta_about_section).assertDoesNotExist()
            node(R.string.theta_about).assertHasClickAction()
            node(R.string.device_permissions_title).assertHasClickAction()
            node(R.string.hub_conversations).assertExists()
            val input = rule.onNode(hasSetTextAction())
            input.performTextReplacement("memories")
            node(R.string.hub_conversations).assertDoesNotExist()
            rule.onNodeWithText("12 entries").assertHasClickAction()
            input.performTextReplacement("no-match-zzzz")
            node(R.string.hub_empty).assertIsDisplayed()
            node(R.string.chat_search_clear).assertDoesNotExist()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_search_clear)).performClick()
            node(R.string.hub_empty).assertDoesNotExist()
            node(R.string.providers_title).assertExists()
        }
    }

    @Test fun searchAliasOpensTheActualPageAndClearingRestoresOtherRows() {
        var selected: SettingsDestination? = null
        screen(content = { SettingsHome({ selected = it }, {}) }) { activity ->
            val input = rule.onNode(hasSetTextAction())
            input.performTextInput("linux")
            rule.onNodeWithText(activity.getString(R.string.providers_title)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.host_cap_title)).performScrollTo().performClick()
            assertEquals(SettingsDestination.HOST_CAPABILITIES, selected)
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_search_clear)).performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.providers_title)).assertExists()
        }
    }

    @Test fun hubHasOneSearchAndOneDeviceEntryAndNavigatesBackToHub() {
        val navigator = SettingsNavigator(SettingsNavigation().open(SettingsDestination.HOME))
        screen(content = {
            when (navigator.navigation.current) {
                SettingsDestination.HOME -> SettingsHome(navigator::open, navigator::back)
                else -> SettingsPage("Child", navigator::back) {}
            }
        }) { activity ->
            for ((label, destination) in listOf(R.string.web_title to SettingsDestination.WEB_SEARCH,
                R.string.device_permissions_title to SettingsDestination.DEVICE_PERMISSIONS)) {
                rule.onAllNodesWithText(activity.getString(label)).assertCountEquals(1)
                rule.onNodeWithText(activity.getString(label)).performScrollTo().performClick()
                assertEquals(destination, navigator.navigation.current)
                rule.onNodeWithContentDescription(activity.getString(R.string.settings_back)).performClick()
                assertEquals(SettingsDestination.HOME, navigator.navigation.current)
            }
        }
    }

    @Test fun openingAndRecomposingDiagnosticsNeverRunsRootUntilClick() {
        var checks = 0
        var redraw by mutableStateOf(false)
        screen(content = {
            Text(if (redraw) "B" else "A")
            DevicePermissionsScreen(back = {}, checkPermission = { context ->
                checks++
                RootRuntime.checkPermission(context, RootBackend { throw java.io.IOException() })
            })
        }) { activity ->
            assertEquals(0, checks)
            rule.runOnIdle { redraw = true }; rule.waitForIdle()
            assertEquals(0, checks)
            rule.onNodeWithText(activity.getString(R.string.device_root_check)).assertDoesNotExist()
            rule.onNodeWithText(activity.getString(R.string.access_control)).performScrollTo().performClick()
            rule.onNodeWithText(activity.getString(R.string.device_root_check)).performScrollTo().performClick()
            val unavailable = activity.getString(R.string.device_root_unavailable)
            rule.waitUntil(timeoutMillis = 5_000) {
                rule.onAllNodesWithText(unavailable).fetchSemanticsNodes().size == 1
            }
            assertEquals(1, checks)
        }
    }

    private fun permissionsLayout(fontScale: Float, dark: Boolean) {
        var root = 0; var accessibility = 0; var overlay = 0
        screen(fontScale, dark, content = {
            DevicePermissionsContent(DevicePermissionsStatus(false, true), RootPermissionState(result = RootPermissionCheck.DENIED),
                true, {}, { root++ }, { accessibility++ }, { overlay++ })
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.device_control_accessibility)).assertExists()
            for (id in listOf(R.string.device_root_check, R.string.device_accessibility_open, R.string.device_overlay_open)) {
                val node = rule.onNodeWithText(activity.getString(id)).performScrollTo()
                val bounds = node.fetchSemanticsNode().boundsInRoot
                assertTrue("$id $bounds", bounds.left >= 0f && bounds.right <= 360f && bounds.height >= 48f)
                node.performClick()
            }
            rule.onNodeWithText(activity.getString(R.string.device_settings_failed)).performScrollTo().assertIsDisplayed()
            assertEquals(listOf(1, 1, 1), listOf(root, accessibility, overlay))
        }
    }
    @Test fun englishSmallScreenLargeTextActionsRemainReachable() = permissionsLayout(1.6f, false)
    @Test @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun chineseSmallScreenLargeTextDarkActionsRemainReachable() = permissionsLayout(1.6f, true)

    @Test fun checkingDisablesRepeatedRootActionAndShowsProgress() {
        screen(content = {
            DevicePermissionsContent(DevicePermissionsStatus(true, true), RootPermissionState(inFlight = true), false, {},
                { error("Disabled") }, {}, {})
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.device_control_root)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.device_root_checking)).performScrollTo().assertIsNotEnabled()
        }
    }

    private fun blockedPermissionsLayout(dark: Boolean) {
        screen(1.6f, dark, content = {
            DevicePermissionsContent(DevicePermissionsStatus(false, true),
                RootPermissionState(inFlight = true, result = RootPermissionCheck.TIMED_OUT), false, {},
                { error("Cleanup still owns the process") }, {}, {})
        }) { activity ->
            rule.onNodeWithText(activity.getString(R.string.device_root_cleanup_waiting))
                .performScrollTo().assertIsNotEnabled()
            for (id in listOf(R.string.device_root_timeout, R.string.device_root_cleanup_blocked,
                R.string.device_root_cleanup_recovery, R.string.device_accessibility_open, R.string.device_overlay_open)) {
                val node = rule.onNodeWithText(activity.getString(id)).performScrollTo().assertIsDisplayed()
                val bounds = node.fetchSemanticsNode().boundsInRoot
                assertTrue("$id $bounds", bounds.left >= 0f && bounds.right <= 360f)
            }
        }
    }
    @Test fun englishBlockedStateExplainsSafeRecoveryAtLargeText() = blockedPermissionsLayout(false)
    @Test @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun chineseBlockedStateExplainsSafeRecoveryAtLargeText() = blockedPermissionsLayout(true)

    @Test fun cancelledPageReentryKeepsResultAndGuardUntilLateCleanup() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val process = object : RootProcess {
            override val rootConfirmed = false
            override val commandStarted = true
            @Volatile override var actualExit = false
            override val outcome = RootOutcome.START_FAILED
            override val exitCode: Int? = null
            override val outputTruncated = false
            override fun requestStop() { stopped.complete(Unit) }
            override fun output() = "" to ""
            override fun close() { check(actualExit) }
        }
        var shown by mutableStateOf(true)
        var starts = 0
        try {
            screen(content = {
                if (shown) DevicePermissionsScreen(back = {}, initialSection = DeviceSection.CONTROL, checkPermission = { context ->
                    RootRuntime.checkPermission(context, RootBackend { starts++; started.complete(Unit); process })
                })
            }) { activity ->
                rule.onNodeWithText(activity.getString(R.string.device_root_check)).performScrollTo().performClick()
                rule.waitUntil { started.isCompleted }
                rule.runOnIdle { shown = false }; rule.waitForIdle()
                rule.onNodeWithText(activity.getString(R.string.device_root_checking)).assertDoesNotExist()
                rule.waitUntil { stopped.isCompleted }
                rule.runOnIdle { shown = true }; rule.waitForIdle()
                rule.onNodeWithText(activity.getString(R.string.device_root_cancelled)).performScrollTo().assertIsDisplayed()
                rule.onNodeWithText(activity.getString(R.string.device_root_cleanup_waiting))
                    .performScrollTo().assertIsNotEnabled()
                rule.onNodeWithText(activity.getString(R.string.device_root_cleanup_recovery)).performScrollTo().assertIsDisplayed()
                assertEquals(1, starts)
                assertNull(runBlocking { RootRuntime.checkPermission(activity, RootBackend { error("Unsafe retry") }) })
                process.actualExit = true
                rule.waitUntil { !RootRuntime.permissionCheck.value.inFlight }
                rule.onNodeWithText(activity.getString(R.string.device_root_cancelled)).performScrollTo().assertIsDisplayed()
                rule.onNodeWithText(activity.getString(R.string.device_root_cleanup_complete)).performScrollTo().assertIsDisplayed()
                rule.onNodeWithText(activity.getString(R.string.device_root_check)).performScrollTo().assertIsEnabled()
                assertEquals(1, starts)
            }
        } finally {
            process.actualExit = true
            withTimeout(5_000) { while (RootRuntime.permissionCheck.value.inFlight) delay(20) }
        }
    }

    @Test fun fullScreenWebSearchKeepsEncryptedKeyAndRequiresClearConfirmation() = runBlocking {
        val directory = Files.createTempDirectory("settings-web-test").toFile()
        val job = SupervisorJob()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = WebSearchSettingsStore(directory, AesGcmSecretCipher("settings-test") { key }, CoroutineScope(job + Dispatchers.IO))
        try {
            store.save(WebSearchSettings(SearchBackend.BRAVE, WebSearchSettings.BRAVE_ENDPOINT, "test-only-credential"))
            var back = 0
            screen(content = { WebSearchSettingsScreen(store) { back++ } }) { activity ->
                rule.waitUntil(5000) { rule.onAllNodesWithText(activity.getString(R.string.web_keep_key)).fetchSemanticsNodes().isNotEmpty() }
                rule.onAllNodesWithText(activity.getString(R.string.web_title)).assertCountEquals(1)
                rule.onNodeWithText("test-only-credential", substring = true).assertDoesNotExist()
                rule.onNodeWithText(activity.getString(R.string.web_save)).performScrollTo().performClick()
                rule.waitUntil(5000) { rule.onAllNodesWithText(activity.getString(R.string.web_saved)).fetchSemanticsNodes().isNotEmpty() }
                assertEquals("test-only-credential", runBlocking { store.read().value!!.key })
                rule.onNodeWithText(activity.getString(R.string.web_restore_default)).performScrollTo().performClick()
                rule.onNodeWithText(activity.getString(R.string.web_cancel)).performClick()
                assertNotNull(runBlocking { store.read().value })
                rule.onNodeWithText(activity.getString(R.string.web_restore_default)).performClick()
                rule.onNodeWithText(activity.getString(R.string.web_confirm)).performClick()
                rule.waitUntil(5000) { rule.onAllNodesWithText(activity.getString(R.string.web_cleared)).fetchSemanticsNodes().isNotEmpty() }
                assertNull(runBlocking { store.read().value })
                rule.onNodeWithText(activity.getString(R.string.settings_web_default_short)).assertIsDisplayed()
                rule.onNodeWithContentDescription(activity.getString(R.string.settings_back)).performClick()
                assertEquals(1, back)
            }
        } finally { job.cancelAndJoin(); directory.deleteRecursively() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun freshWebSearchShowsDefaultWithoutConfigurationFields() = webDefaultScreen(savedBrave = false)

    @Test fun unreadableWebSettingsRequireConfirmationBeforeRestoringDefault() = runBlocking {
        val directory = Files.createTempDirectory("settings-damaged-test").toFile()
        val job = SupervisorJob()
        val record = directory.resolve("web-search.bin")
        val damaged = byteArrayOf(1, 2, 3)
        record.writeBytes(damaged)
        val store = WebSearchSettingsStore(directory, AesGcmSecretCipher("settings-test") { error("Unavailable key") }, CoroutineScope(job + Dispatchers.IO))
        try {
            screen(content = { WebSearchSettingsScreen(store) {} }) { activity ->
                fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
                rule.waitUntil(5000) { rule.onAllNodesWithText(activity.getString(R.string.web_unreadable)).fetchSemanticsNodes().isNotEmpty() }
                node(R.string.settings_web_default_short).assertIsDisplayed()
                node(R.string.web_save).performScrollTo().performClick()
                node(R.string.web_replace).assertIsDisplayed()
                node(R.string.web_cancel).performClick()
                assertArrayEquals(damaged, record.readBytes())
                node(R.string.web_restore_default).performScrollTo().performClick()
                node(R.string.web_cancel).performClick()
                assertArrayEquals(damaged, record.readBytes())
                node(R.string.web_save).performScrollTo().performClick()
                node(R.string.web_confirm).performClick()
                rule.waitUntil(5000) { rule.onAllNodesWithText(activity.getString(R.string.web_saved)).fetchSemanticsNodes().isNotEmpty() }
                node(R.string.web_unreadable).assertDoesNotExist()
                assertEquals("THETA-WEB-CLEARED-1", record.readText())
            }
        } finally { job.cancelAndJoin(); directory.deleteRecursively() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun customSearchAndReaderRevealOnlyTheirOwnSettingsInMaterial() = verifyWebOptions(UiStyle.MATERIAL3)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun customSearchAndReaderRevealOnlyTheirOwnSettingsInMiuix() = verifyWebOptions(UiStyle.HYPER)

    private fun verifyWebOptions(style: UiStyle) = runBlocking {
        val directory = Files.createTempDirectory("web-options").toFile()
        val job = SupervisorJob()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = WebSearchSettingsStore(directory, AesGcmSecretCipher("settings-test") { key }, CoroutineScope(job + Dispatchers.IO))
        try {
            screen(fontScale = 1.35f, style = style, content = { WebSearchSettingsScreen(store) {} }) { activity ->
                fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
                val searchTitle = R.string.batch_d_web_backend
                val readerTitle = R.string.web_fetch_section
                rule.waitUntil(5000) { rule.onAllNodesWithText(activity.getString(searchTitle)).fetchSemanticsNodes().isNotEmpty() }
                fun choose(title: Int, option: Int) {
                    node(title).performScrollTo().performClick()
                    node(option).assertIsDisplayed().performClick()
                }
                node(R.string.web_custom_search).assertDoesNotExist()
                node(R.string.web_service_endpoint).assertDoesNotExist()
                choose(searchTitle, R.string.web_custom_search)
                node(R.string.web_service_endpoint).performScrollTo().assertIsDisplayed()
                node(R.string.web_headers).assertDoesNotExist()
                node(R.string.web_request_options).performScrollTo().performClick()
                node(R.string.web_headers).performScrollTo().assertIsDisplayed()
                node(R.string.web_request_options).performScrollTo().performClick()
                node(R.string.web_headers).assertDoesNotExist()
                choose(searchTitle, R.string.settings_web_default_short)
                node(R.string.web_service_endpoint).assertDoesNotExist()
                choose(readerTitle, R.string.web_custom_reader)
                node(R.string.web_fetch_key).performScrollTo().assertIsDisplayed()
                node(R.string.web_key).assertDoesNotExist()
                choose(readerTitle, R.string.web_direct)
                node(R.string.web_fetch_key).assertDoesNotExist()
                assertNull(runBlocking { store.read().value })
            }
        } finally { job.cancelAndJoin(); directory.deleteRecursively() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "zh-w360dp-h640dp-mdpi")
    fun savingDefaultRemovesBraveConfigurationAtLargeFont() = webDefaultScreen(savedBrave = true)

    private fun webDefaultScreen(savedBrave: Boolean) = runBlocking {
        val directory = Files.createTempDirectory("settings-default-test").toFile()
        val job = SupervisorJob()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = WebSearchSettingsStore(directory, AesGcmSecretCipher("settings-test") { key }, CoroutineScope(job + Dispatchers.IO))
        try {
            if (savedBrave) store.save(WebSearchSettings(SearchBackend.BRAVE, WebSearchSettings.BRAVE_ENDPOINT, "fixture"))
            screen(fontScale = if (savedBrave) 1.4f else 1f, dark = savedBrave, content = { WebSearchSettingsScreen(store) {} }) { activity ->
                fun node(id: Int) = rule.onNodeWithText(activity.getString(id))
                val default = node(R.string.settings_web_default_short)
                val selector = node(R.string.batch_d_web_backend)
                rule.waitUntil(5000) { rule.onAllNodes(hasText(activity.getString(R.string.batch_d_web_backend)) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
                if (savedBrave) {
                    node(R.string.settings_web_brave_short).assertIsDisplayed()
                    default.assertDoesNotExist()
                    selector.performScrollTo().performClick()
                    default.assertIsNotSelected().performClick()
                }
                default.assertIsDisplayed()
                node(R.string.settings_web_brave_short).assertDoesNotExist()
                rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
                if (savedBrave) {
                    rule.onNodeWithText(activity.getString(R.string.web_active_label,
                        activity.getString(R.string.settings_web_brave_short))).performScrollTo().assertIsDisplayed()
                    node(R.string.web_save).performScrollTo().performClick()
                    rule.waitUntil(5000) { rule.onAllNodesWithText(activity.getString(R.string.web_saved)).fetchSemanticsNodes().isNotEmpty() }
                    node(R.string.web_saved).performScrollTo().assertIsDisplayed()
                    assertNull(runBlocking { store.read().value })
                    assertEquals("THETA-WEB-CLEARED-1", directory.resolve("web-search.bin").readText())
                } else {
                    node(R.string.web_restore_default).assertDoesNotExist()
                    node(R.string.web_default_hint).performScrollTo().assertIsDisplayed()
                    default.performScrollTo().assertIsDisplayed()
                }
                System.getenv("THETA_WEB_UI_EVIDENCE")?.let { dir ->
                    val name = if (savedBrave) "zh-dark-default-saved.png" else "en-light-default.png"
                    java.io.File(dir, name).outputStream().use {
                        check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                }
            }
        } finally { job.cancelAndJoin(); directory.deleteRecursively() }
    }
}
