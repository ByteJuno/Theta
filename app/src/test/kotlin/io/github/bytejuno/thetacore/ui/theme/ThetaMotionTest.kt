package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.ui.plugins.PluginsScreen
import io.github.bytejuno.thetacore.settings.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThetaMotionTest {
    private var durationScale = 1f
    @OptIn(ExperimentalTestApi::class)
    @get:Rule val rule = createEmptyComposeRule(effectContext = object : androidx.compose.ui.MotionDurationScale {
        override val scaleFactor: Float get() = durationScale
    })
    private fun screen(content: @Composable () -> Unit, test: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent(content) })
            rule.waitForIdle()
            test(activity)
        } finally { rule.mainClock.autoAdvance = true; controller.pause().stop().destroy() }
    }

    private fun update(block: () -> Unit) {
        rule.runOnIdle {
            block()
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    @Test fun directionAndBoundedNoOvershootSpecs() {
        val chat = SettingsNavigation()
        val home = chat.open(SettingsDestination.HOME)
        val child = home.open(SettingsDestination.LANGUAGE)
        assertTrue(settingsForward(chat, home))
        assertTrue(settingsForward(home, child))
        assertFalse(settingsForward(child, home))
        assertFalse(settingsForward(home, chat))
        assertTrue(settingsForward(home, chat.open(SettingsDestination.SAFETY)))
        for (style in UiStyle.entries) {
            assertTrue(thetaPageTransition(true, style).targetContentZIndex > thetaPageTransition(false, style).targetContentZIndex)
            val samples = (0..100).map { ThetaMotion.easing(style).transform(it / 100f) }
            assertEquals(0f, samples.first(), 0f)
            assertEquals(1f, samples.last(), 0f)
            assertTrue(samples.all { it in 0f..1f })
            assertTrue(samples.zipWithNext().all { (a, b) -> b >= a })
        }
        assertTrue(listOf(ThetaMotion.PAGE, ThetaMotion.PAGE_EXIT, ThetaMotion.HYPER_PAGE,
            ThetaMotion.EXPAND, ThetaMotion.COLLAPSE, ThetaMotion.HYPER_EXPAND, ThetaMotion.HYPER_COLLAPSE,
            ThetaMotion.SESSION, ThetaMotion.SESSION_EXIT, ThetaMotion.CONTROL, ThetaMotion.HYPER_CONTROL).all { it in 1..280 })
        // Miuix (Hyper) and Material 3 must use distinct motion curves and transitions.
        val md3Mid = ThetaMotion.easing(UiStyle.MATERIAL3).transform(0.35f)
        val hyperMid = ThetaMotion.easing(UiStyle.HYPER).transform(0.35f)
        assertNotEquals("Hyper and Material 3 easing curves must be distinct", md3Mid, hyperMid, 0.01f)
        assertNotEquals(thetaPageTransition(true, UiStyle.MATERIAL3).targetContentEnter,
            thetaPageTransition(true, UiStyle.HYPER).targetContentEnter)
        assertNotEquals(thetaExpandEnter(UiStyle.MATERIAL3), thetaExpandEnter(UiStyle.HYPER))
        assertNotEquals(thetaControlMorph(UiStyle.MATERIAL3).targetContentEnter,
            thetaControlMorph(UiStyle.HYPER).targetContentEnter)
        assertNotEquals(thetaSessionCrossfade(UiStyle.MATERIAL3).targetContentEnter,
            thetaSessionCrossfade(UiStyle.HYPER).targetContentEnter)
    }

    @Test fun rapidBackUsesOnlyTargetAndRetainsParentState() {
        val navigator = SettingsNavigator()
        val backOwners = mutableListOf<SettingsDestination?>()
        screen(content = {
            MaterialTheme {
                SettingsRouteMotion(navigator.navigation) { destination ->
                    var value by rememberSaveable { mutableStateOf("") }
                    SettingsPage(destination?.name ?: "Chat", {
                        backOwners += destination
                        navigator.back()
                    }) {
                        TextField(value, { value = it })
                        Button(onClick = { navigator.open(if (destination == null) SettingsDestination.HOME else SettingsDestination.LANGUAGE) }) {
                            Text("Next")
                        }
                    }
                }
            }
        }) { activity ->
            rule.onNodeWithText("Next").performClick()
            rule.onNode(hasSetTextAction()).performTextInput("parent draft")
            rule.onNodeWithText("Next").performClick()
            rule.onAllNodesWithText("LANGUAGE").assertCountEquals(1)
            rule.mainClock.autoAdvance = false
            update { activity.onBackPressedDispatcher.onBackPressed() }
            rule.mainClock.advanceTimeByFrame()
            rule.mainClock.advanceTimeByFrame()
            rule.onAllNodesWithText("HOME").assertCountEquals(1)
            rule.onNodeWithText("parent draft").assertExists()
            update { activity.onBackPressedDispatcher.onBackPressed() }
            rule.mainClock.advanceTimeBy(300)
            assertEquals(listOf(SettingsDestination.LANGUAGE, SettingsDestination.HOME), backOwners)
            assertNull(navigator.navigation.current)
            rule.onAllNodesWithText("Chat").assertCountEquals(1)
            rule.onAllNodesWithText("Next").assertCountEquals(1)
        }
    }

    @Test fun sessionStreamDoesNotRestartContentButSessionSwitchDoes() {
        var snapshot by mutableStateOf(snapshot())
        screen(content = {
            MaterialTheme { Column(Modifier.fillMaxSize()) { ChatReadingFlow(snapshot, actions()) } }
        }) { _ ->
            val originalNode = rule.onNodeWithText("Hello").fetchSemanticsNode().id
            rule.runOnIdle { snapshot = snapshot.copy(stream = "Streaming") }
            rule.runOnIdle { snapshot = snapshot.copy(stream = "Streaming more") }
            rule.runOnIdle { snapshot = snapshot.copy(chat = snapshot.chat.copy(messages = snapshot.chat.messages + message(Role.ASSISTANT, textPart("Done")))) }
            assertEquals("Streaming/append must keep the current message composition", originalNode,
                rule.onNodeWithText("Hello").fetchSemanticsNode().id)
            rule.runOnIdle { snapshot = snapshot.copy(chat = snapshot.chat.copy(sessionId = "two")) }
            rule.waitForIdle()
            assertNotEquals(originalNode, rule.onNodeWithText("Hello").fetchSemanticsNode().id)
            rule.onAllNodesWithText("Done").assertCountEquals(1)
        }
    }

    @Test fun readingNavigationSurvivesSessionMotion() = readingNavigation(false, 1f)

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun readingNavigationSurvivesSessionMotionInChineseLargeText() = readingNavigation(true, 1.6f)

    private fun readingNavigation(dark: Boolean, scale: Float) {
        val messages = listOf(
            message(Role.USER, textPart("First question")),
            message(Role.ASSISTANT, textPart("First answer")),
            message(Role.USER, textPart("Second question")),
            message(Role.ASSISTANT, reasoningPart("Intermediate reasoning", null), textPart("Second answer")),
        )
        var snapshot by mutableStateOf(snapshot().copy(chat = ChatState(
            loading = false, sessionId = "one", messages = messages, messageOffset = 4,
        )))
        screen(content = {
            val colors = thetaBrandScheme(dark)
            CompositionLocalProvider(LocalThetaThemeTokens provides thetaTokens(colors).copy(
                uiStyle = if (dark) UiStyle.HYPER else UiStyle.MATERIAL3),
                LocalDensity provides Density(1f, scale),
                top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled provides squircleShaderSupported) {
                MaterialTheme(colorScheme = colors) {
                    Surface { ChatNavigationHost(snapshot, actions()) { _, _, _, trail ->
                        Column(Modifier.fillMaxSize()) { ChatReadingFlow(snapshot, actions(), trail = trail) }
                    } }
                }
            }
        }) { activity ->
            val original = rule.onNodeWithText("Second question").fetchSemanticsNode().id
            rule.onRoot().performTouchInput { swipeLeft() }
            rule.onNodeWithText(activity.getString(R.string.chat_nav_qa_only)).performClick()
            // Selecting a turn closes the outline and returns to the same animated timeline.
            rule.onNodeWithText("Second question")
                .assertIsDisplayed().performClick()
            rule.onNodeWithText(activity.getString(R.string.chat_nav_qa_only_banner)).assertIsDisplayed()
            rule.onNodeWithText("Intermediate reasoning").assertDoesNotExist()
            assertEquals(original, rule.onNodeWithText("Second question").fetchSemanticsNode().id)
            System.getenv("THETA_MOTION_EVIDENCE")?.let { directory ->
                File(directory, "reading-${if (dark) "zh-dark-large" else "en-light"}.png").outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            rule.runOnIdle {
                snapshot = snapshot.copy(chat = snapshot.chat.copy(
                    messages = listOf(message(Role.USER, textPart("Earlier question")),
                        message(Role.ASSISTANT, textPart("Earlier answer"))) + messages,
                    messageOffset = 2,
                ))
            }
            rule.onNodeWithText(activity.getString(R.string.chat_nav_qa_only_banner)).assertIsDisplayed()
            assertEquals("Prepending history must retain the current composition", original,
                rule.onNodeWithText("Second question").fetchSemanticsNode().id)
            rule.runOnIdle { snapshot = snapshot.copy(chat = snapshot.chat.copy(sessionId = "two")) }
            rule.onNodeWithText(activity.getString(R.string.chat_nav_qa_only_banner)).assertDoesNotExist()
            rule.onAllNodesWithText("Second answer").assertCountEquals(1)
            rule.onNodeWithText("Intermediate reasoning").assertIsDisplayed()
            assertNotEquals(original, rule.onNodeWithText("Second question").fetchSemanticsNode().id)
        }
    }

    @Test fun reasoningAndSendStopKeepOnlyCurrentActions() {
        var active by mutableStateOf(false)
        var sends = 0
        var stops = 0
        screen(content = {
            MaterialTheme { Column {
                ChatReasoning("**Plan**\nReasoning details")
                ChatComposerSurface(false, snapshot().copy(chat = snapshot().chat.copy(active = active), models = readyChatModel()),
                    actions().copy(send = { sends++ }, stop = { stops++ }))
            } }
        }) { activity ->
            rule.onNodeWithText("Plan").performClick()
            // Expanded reasoning first shows plain text while Markdown parses in the background.
            val rendered = hasText("Plan", substring = true) and hasText("Reasoning details", substring = true) and
                !hasText("**Plan**", substring = true)
            rule.waitUntil(timeoutMillis = 5_000) { rule.onAllNodes(rendered).fetchSemanticsNodes().size == 1 }
            rule.onNode(rendered).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.timeline_reasoning)).performClick()
            rule.onNodeWithText("Reasoning details", substring = true).assertDoesNotExist()
            rule.onNodeWithText("Plan").assertIsDisplayed()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_send)).assertIsEnabled().performClick()
            rule.mainClock.autoAdvance = false
            update { active = true }
            rule.mainClock.advanceTimeByFrame(); rule.mainClock.advanceTimeByFrame()
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_send)).assertDoesNotExist()
            rule.mainClock.advanceTimeBy(280)
            rule.onNodeWithContentDescription(activity.getString(R.string.chat_stop)).performClick()
            assertEquals("send callback", 1, sends); assertEquals("stop callback", 1, stops)
        }
    }

    @Test fun zeroMotionScaleDisposesOutgoingPageWithinFrames() {
        durationScale = 0f
        var plugins by mutableStateOf(false)
        val live = mutableSetOf<Boolean>()
        screen(content = {
            MaterialTheme { ThetaHostRoutes(plugins) { page ->
                DisposableEffect(page) { live += page; onDispose { live -= page } }
                Text(if (page) "Plugins" else "Chat")
            } }
        }) { _ ->
            rule.mainClock.autoAdvance = false
            update { plugins = true }
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
            assertEquals(setOf(true), live)
            rule.onAllNodesWithText("Plugins").assertCountEquals(1)
        }
    }

    @Test fun materialEnglishMotionRenders() = renderMotion(UiStyle.MATERIAL3, false, 1f)
    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun hyperChineseLargeMotionRenders() = renderMotion(UiStyle.HYPER, true, 1.6f)

    private fun renderMotion(style: UiStyle, dark: Boolean, scale: Float) {
        val navigator = SettingsNavigator(SettingsNavigation().open(SettingsDestination.HOME))
        screen(content = {
            val colors = thetaBrandScheme(dark)
            CompositionLocalProvider(LocalThetaThemeTokens provides thetaTokens(colors).copy(uiStyle = style),
                LocalDensity provides Density(1f, scale),
                top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled provides squircleShaderSupported) {
                MaterialTheme(colorScheme = colors) {
                    Surface { SettingsRouteMotion(navigator.navigation) { page ->
                        if (page == SettingsDestination.HOME) SettingsHome(navigator::open, navigator::back)
                        else SettingsPage("Theta", navigator::back) { ChatReasoning("Compose motion") }
                    } }
                }
            }
        }) { _ ->
            fun capture(label: String) {
                System.getenv("THETA_MOTION_EVIDENCE")?.let { directory ->
                    File(directory, "${style.name.lowercase()}-$label.png").outputStream().use {
                        check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                }
            }
            rule.mainClock.autoAdvance = false
            update { navigator.open(SettingsDestination.LANGUAGE) }
            rule.mainClock.advanceTimeBy(112)
            capture("push")
            rule.mainClock.advanceTimeBy(200)
            rule.onAllNodesWithText("Theta").assertCountEquals(1)
            capture("settled")
            update { navigator.back() }
            rule.mainClock.advanceTimeBy(112)
            capture("pop")
            rule.mainClock.advanceTimeBy(200)
            rule.onNodeWithText("Theta").assertDoesNotExist()
        }
    }

    @Test fun discoverDownloadKeepsCancelAboveList() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.getSharedPreferences("market-source", 0).edit()
                .putString("url", "https://example.invalid/index.json").apply()
            val manager = PluginManager(activity)
            var staging by mutableStateOf(false)
            var cancelled = 0
            activity.setContentView(ComposeView(activity).apply { setContent {
                MaterialTheme {
                    PluginsScreen(manager, { _, _ -> }, emptyList(), emptyList(), emptyList(), emptyList(),
                        PluginRestorePolicy(false, false, emptySet()), false, null, false, staging, false,
                        HostEnvironmentStatus(), onBack = {}, onResume = {}, onRefreshEnvironment = {},
                        onOpenAccessibility = {}, onTool = {}, onCancelReading = { cancelled++ },
                        onRetryCleanup = {}, onOpen = {}, onPick = {}, onPickData = {}, onOpenData = {},
                        onToggleData = {}, onUninstallData = {}, onToggle = {}, onUninstall = {},
                        onRollback = {}, onRemoveRejected = {})
                }
            } })
            rule.onNodeWithText(activity.getString(R.string.market_discover)).performClick()
            rule.runOnIdle { staging = true }
            rule.waitForIdle()
            val cancel = rule.onNodeWithText(activity.getString(R.string.cancel))
            val first = rule.onNodeWithText(activity.getString(R.string.market_invalid))
            val cancelBounds = cancel.fetchSemanticsNode().boundsInRoot
            val firstBounds = first.fetchSemanticsNode().boundsInRoot
            cancel.performTouchInput { click() }
            assertTrue("Download cancel must precede the discovery list", cancelBounds.bottom <= firstBounds.top)
            assertEquals("Visible cancel must accept a touch", 1, cancelled)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun outgoingSettingsPageStopsKeyboardInput() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val navigator = SettingsNavigator()
            var text by mutableStateOf("")
            var focused = false
            activity.setContentView(ComposeView(activity).apply { setContent {
                MaterialTheme {
                    SettingsRouteMotion(navigator.navigation) { destination ->
                        if (destination == null) {
                            Column(Modifier.fillMaxSize()) {
                                TextField(text, { text = it }, Modifier.onFocusChanged { focused = it.isFocused })
                                Button({ navigator.open(SettingsDestination.HOME) }) { Text("Open settings") }
                            }
                        } else SettingsPage("Settings", navigator::back) { Text("Settings body") }
                    }
                }
            } })
            rule.onNode(hasSetTextAction()).performTextInput("draft")
            assertTrue(focused)
            rule.mainClock.autoAdvance = false
            rule.onNodeWithText("Open settings").performTouchInput { click() }
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
            rule.waitForIdle()
            rule.onRoot().performKeyInput { pressKey(Key.A) }
            assertFalse("Outgoing page must release input focus", focused)
            assertEquals("draft", text)
        } finally { rule.mainClock.autoAdvance = true; controller.pause().stop().destroy() }
    }

    @Test fun outgoingScrollableSettingsPageReleasesDescendantFocus() {
        val navigator = SettingsNavigator(SettingsNavigation().open(SettingsDestination.HOME))
        var text by mutableStateOf("")
        var focused = false
        screen({ MaterialTheme {
            SettingsRouteMotion(navigator.navigation) { destination ->
                if (destination == SettingsDestination.HOME) SettingsPage("Old page", navigator::back) {
                    TextField(text, { text = it }, Modifier.onFocusChanged { focused = it.isFocused })
                } else SettingsPage("New page", navigator::back) { Text("New content") }
            }
        } }) {
            rule.onNode(hasSetTextAction()).performTextInput("draft")
            assertTrue(focused)
            rule.mainClock.autoAdvance = false
            update { navigator.open(SettingsDestination.LANGUAGE) }
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            rule.onRoot().performKeyInput { pressKey(Key.A) }
            assertFalse("Retiring a scroll container must release its descendant's focus", focused)
            assertEquals("draft", text)
        }
    }

    @Test fun outgoingPageReleasePreservesIncomingAutoFocus() {
        val navigator = SettingsNavigator(SettingsNavigation().open(SettingsDestination.HOME))
        var oldText by mutableStateOf("")
        var newText by mutableStateOf("")
        var newFocused = false
        screen({ MaterialTheme {
            SettingsRouteMotion(navigator.navigation) { destination ->
                SettingsPage(destination?.name.orEmpty(), navigator::back) {
                    if (destination == SettingsDestination.HOME) TextField(oldText, { oldText = it })
                    else {
                        val requester = remember { FocusRequester() }
                        TextField(newText, { newText = it }, Modifier.focusRequester(requester)
                            .onFocusChanged { newFocused = it.isFocused })
                        LaunchedEffect(requester) { requester.requestFocus() }
                    }
                }
            }
        } }) {
            rule.onNode(hasSetTextAction()).performTextInput("draft")
            rule.mainClock.autoAdvance = false
            update { navigator.open(SettingsDestination.LANGUAGE) }
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            rule.onRoot().performKeyInput { pressKey(Key.A) }
            assertTrue("The incoming page must retain its new focus", newFocused)
            assertEquals("a", newText)
            assertEquals("draft", oldText)
        }
    }

    @Test fun subpageTransitionRetiresOutgoingAndPreservesParentState() {
        var inChild by mutableStateOf(false)
        var parentClicks = 0
        screen(content = {
            ThetaSubpageTransition(
                targetState = inChild,
                depthOf = { if (it) 1 else 0 },
            ) { child ->
                if (!child) {
                    var count by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
                    Column {
                        Button(onClick = { parentClicks++; count++ }) { Text("Parent $count") }
                        Button(onClick = { inChild = true }) { Text("Open child") }
                    }
                } else {
                    Button(onClick = { inChild = false }) { Text("Child page") }
                }
            }
        }) {
            rule.onNodeWithText("Parent 0").performClick()
            rule.onNodeWithText("Parent 1").assertIsDisplayed()
            rule.mainClock.autoAdvance = false
            rule.onNodeWithText("Open child").performClick()
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            // Outgoing parent is retired from semantics immediately while sliding out.
            rule.onAllNodesWithText("Parent 1").assertCountEquals(0)
            rule.mainClock.advanceTimeBy(400)
            rule.onNodeWithText("Child page").assertIsDisplayed().performClick()
            rule.mainClock.advanceTimeBy(400)
            rule.onNodeWithText("Parent 1").assertIsDisplayed()
            assertEquals(1, parentClicks)
        }
    }

    private sealed interface TestSubpageRoute {
        data object Root : TestSubpageRoute
        data class Child(val id: String) : TestSubpageRoute
    }

    @Test fun subpageTransitionAcceptsNonSerializableSealedRouteKeys() {
        var route: TestSubpageRoute by mutableStateOf(TestSubpageRoute.Root)
        screen(content = {
            ThetaSubpageTransition(
                targetState = route,
                depthOf = { if (it is TestSubpageRoute.Root) 0 else 1 },
            ) { activeRoute ->
                when (activeRoute) {
                    TestSubpageRoute.Root -> Button(onClick = { route = TestSubpageRoute.Child("alpha") }) {
                        Text("Root route")
                    }
                    is TestSubpageRoute.Child -> Button(onClick = { route = TestSubpageRoute.Root }) {
                        Text("Child:${activeRoute.id}")
                    }
                }
            }
        }) {
            rule.onNodeWithText("Root route").assertIsDisplayed().performClick()
            rule.onNodeWithText("Child:alpha").assertIsDisplayed().performClick()
            rule.onNodeWithText("Root route").assertIsDisplayed()
        }
    }

    @Test fun hoistedHostStateHolderPreservesSettingsStackAcrossPluginOverlay() {
        var showOverlay by mutableStateOf(false)
        var showPlugins by mutableStateOf(false)
        screen(content = {
            val hostStateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            if (showOverlay) {
                Button(onClick = { showOverlay = false }) { Text("Plugin overlay") }
            } else {
                ThetaHostRoutes(showPlugins, hostStateHolder) { plugins ->
                    if (!plugins) {
                        val navigator = rememberSettingsNavigator()
                        Column {
                            Text("Stack:${navigator.navigation.current?.name ?: "CHAT"}")
                            Button(onClick = { navigator.open(SettingsDestination.HOME) }) { Text("Go settings") }
                        }
                    } else {
                        Text("Plugins route")
                    }
                }
            }
        }) {
            rule.onNodeWithText("Go settings").performClick()
            rule.onNodeWithText("Stack:HOME").assertIsDisplayed()
            update { showOverlay = true }
            rule.onNodeWithText("Plugin overlay").performClick()
            rule.onNodeWithText("Stack:HOME").assertIsDisplayed()
        }
    }

    private fun snapshot() = ChatUiSnapshot(ChatState(loading = false, sessionId = "one",
        messages = listOf(message(Role.USER, textPart("Hello")))), ModelSelectionState(), ChatApprovalSettings(),
        ChatPersonaState(busy = false), "", ChatDraftSnapshot("send this", emptyList(), null), 0)
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })
}
