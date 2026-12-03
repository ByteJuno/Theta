package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.AppearanceSettingsScreen
import io.github.bytejuno.thetacore.settings.SettingsDestination
import io.github.bytejuno.thetacore.settings.SettingsNavigator
import io.github.bytejuno.thetacore.settings.rememberSettingsNavigator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class ThemeStyleStateTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun switchingBothStylesKeepsSettingsNavigationStateAndEffects() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            lateinit var preference: ThemePreferenceState
            lateinit var navigator: SettingsNavigator
            lateinit var draft: MutableState<String>
            var ready = false
            var starts = 0
            var disposals = 0
            var revision by mutableIntStateOf(0)
            var renderedRevision = -1
            var renderedStyle = UiStyle.MATERIAL3
            var renderedPrimary = thetaBrandScheme(false).primary
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    val currentRevision = revision
                    ThetaTheme(systemDark = false) {
                        preference = LocalThemePreferenceState.current
                        navigator = rememberSettingsNavigator()
                        draft = rememberSaveable { mutableStateOf("") }
                        renderedRevision = currentRevision
                        renderedStyle = LocalThetaThemeTokens.current.uiStyle
                        renderedPrimary = MaterialTheme.colorScheme.primary
                        ready = true
                        DisposableEffect(Unit) {
                            starts++
                            onDispose { disposals++ }
                        }
                        if (navigator.navigation.current == SettingsDestination.APPEARANCE) {
                            AppearanceSettingsScreen(navigator::back)
                        } else {
                            Text("Chat")
                        }
                    }
                }
            })
            rule.waitUntil(5000) { ready && !preference.loading }
            rule.runOnIdle {
                navigator.open(SettingsDestination.HOME)
                navigator.open(SettingsDestination.APPEARANCE)
                draft.value = "Retained page state"
            }
            for ((style, label) in listOf(
                UiStyle.HYPER to R.string.ui_style_hyper,
                UiStyle.MATERIAL3 to R.string.ui_style_material,
            )) {
                rule.onNodeWithText(activity.getString(label)).performScrollTo().performClick()
                rule.waitUntil(5000) { !preference.saving && renderedStyle == style }
                rule.runOnIdle { revision++ }
                rule.waitForIdle()
                assertEquals(SettingsDestination.APPEARANCE, navigator.navigation.current)
                assertEquals("Retained page state", draft.value)
                assertEquals(1, starts)
                assertEquals(0, disposals)
                assertEquals(revision, renderedRevision)
                assertEquals(if (style == UiStyle.HYPER) hyperBrandScheme(false).primary else thetaBrandScheme(false).primary,
                    renderedPrimary)
                rule.onNodeWithText(activity.getString(label)).assertIsSelected()
            }
        } finally { controller.pause().stop().destroy() }
    }
}
