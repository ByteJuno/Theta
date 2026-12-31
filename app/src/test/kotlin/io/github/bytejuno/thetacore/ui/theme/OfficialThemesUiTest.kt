package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.*
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.settings.AppearanceSettingsScreen
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Native Robolectric rendering of the real installed palettes and host components. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfficialThemesUiTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun englishLightThemesSelectAndRenderChat() = exercise(false)

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun chineseDarkThemesAtLargeFontSelectAndRenderChat() = exercise(true)

    private fun exercise(zh: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val root = Files.createTempDirectory("theta-official-ui").toFile()
        try {
            val activity = controller.get()
            val context = object : ContextWrapper(activity) {
                override fun getFilesDir() = root.resolve("files").apply { mkdirs() }
                override fun getCacheDir() = root.resolve("cache").apply { mkdirs() }
                override fun getNoBackupFilesDir() = root.resolve("preferences").apply { mkdirs() }
                override fun getApplicationContext(): Context = this
            }
            installOfficialThemes(PluginDataCatalog(context.filesDir, 1))
            val manager = PluginManager(context)
            var settings by mutableStateOf(true)
            lateinit var state: ThemePreferenceState
            lateinit var choices: ThemeChoices
            lateinit var tokens: ThetaThemeTokens
            var ready = false
            var sent = 0
            val actions = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { sent++ }, {}, {}, {}, {}, {}, {}, {},
                { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })
            val question = if (zh) "给我一个阅读建议。" else "Suggest a reading ritual."
            val answer = if (zh) "**慢下来，读一页。**\n\n留十分钟，记下一句喜欢的话。" else
                "**Slow down. Read one page.**\n\nSet aside ten minutes and save a sentence you love."
            val messages = listOf(message(Role.USER, textPart(question)), message(Role.ASSISTANT, textPart(answer)))
            val snapshot = ChatUiSnapshot(ChatState(loading = false, sessionId = "theme-demo", messages = messages),
                readyChatModel(), ChatApprovalSettings(), ChatPersonaState(busy = false), "",
                ChatDraftSnapshot(if (zh) "继续" else "Tell me more", emptyList(), null), 1)
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                LaunchedEffect(manager) { manager.restore() }
                CompositionLocalProvider(LocalContext provides context, LocalDensity provides Density(1f, if (zh) 1.6f else 1f)) {
                    ThetaTheme(systemDark = zh, manager = manager) {
                        state = LocalThemePreferenceState.current
                        choices = LocalThemeChoices.current
                        tokens = LocalThetaThemeTokens.current
                        ready = true
                        if (settings) AppearanceSettingsScreen { settings = false }
                        else Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                            ChatWindowLayout { compact ->
                                Text(choices.themes.single { it.key == state.preference.themeKey }.displayName,
                                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
                                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(tokens.messageGap)) {
                                    messages.forEach { ChatMessage(it, snapshot, actions) }
                                }
                                ChatComposerSurface(compact, snapshot, actions)
                            }
                        }
                    }
                }
            }
            fun await(condition: () -> Boolean) {
                rule.waitUntil(10_000) {
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    rule.mainClock.advanceTimeByFrame()
                    condition()
                }
                rule.waitForIdle()
            }
            await { ready && !state.loading && !choices.loading && choices.themes.size == 3 }
            for (id in listOf("warm-paper", "emerald-mist", "midnight-ink")) {
                rule.runOnIdle { settings = true }
                val theme = choices.themes.single { it.id == id }
                val option = rule.onNodeWithText(theme.displayName, substring = true).performScrollTo()
                option.assertIsDisplayed().assertIsEnabled()
                assertTrue(option.fetchSemanticsNode().boundsInRoot.height >= 48f)
                option.performClick()
                await { !state.saving && state.preference.themeKey == theme.key }
                option.assertIsSelected()
                assertEquals(theme.messageStyle, tokens.messageStyle)
                if (id == "midnight-ink") capture(if (zh) "zh-dark-320-large-chooser" else "en-light-360-chooser")
                rule.runOnIdle { settings = false }
                rule.onNodeWithText(question).assertIsDisplayed()
                // Markdown parsing runs off-thread; capture the completed reply,
                // not its intentionally temporary plain-text fallback.
                val heading = if (zh) "慢下来，读一页。" else "Slow down. Read one page."
                await { rule.onAllNodesWithText(heading).fetchSemanticsNodes().isNotEmpty() }
                rule.onNodeWithText(heading).assertIsDisplayed()
                val send = rule.onNodeWithContentDescription(activity.getString(R.string.chat_send))
                send.assertIsDisplayed().assertIsEnabled()
                // The existing icon is 40dp; Compose expands its touch area to 48dp.
                send.assertTouchHeightIsEqualTo(48.dp).assertTouchWidthIsEqualTo(48.dp)
                capture((if (zh) "zh-dark-320-large-" else "en-light-360-") + id)
                send.performClick()
            }
            rule.runOnIdle { assertEquals(3, sent) }
        } finally { controller.pause().stop().destroy(); root.deleteRecursively() }
    }

    private fun capture(name: String) {
        // Draw even without an evidence directory. A semantics-only check misses shader
        // compilation failures when scrolling the theme chooser or displaying a chat.
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        assertTrue(bitmap.width > 0 && bitmap.height > 0)
        val directory = System.getenv("THETA_UI_EVIDENCE") ?: return
        File(directory, "$name.png").outputStream().use {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}

internal fun readyChatModel() = ModelSelectionState(ProviderCatalog(
    listOf(ConfiguredProvider(ProviderConnection("demo", "Demo", "https://example.invalid"),
        listOf(EnabledModel("Atlas")))), ModelBindings(ModelRef("demo", "Atlas"))))
