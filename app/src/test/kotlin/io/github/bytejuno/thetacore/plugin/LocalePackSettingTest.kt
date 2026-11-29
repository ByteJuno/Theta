package io.github.bytejuno.thetacore.plugin

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.AppLanguageSetting
import io.github.bytejuno.thetacore.ProvideLocalePacks
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class LocalePackSettingTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun explicitChoiceAndRevocationUpdateTheCurrentScreen() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val catalog = PluginDataCatalog(activity.filesDir, 1)
            val id = "test.locales"
            installPromptBundle(catalog, mapOf(
                "theta-plugin.json" to """{"schema":1,"type":"data","id":"$id","name":"French","version":"1","versionCode":1,"apiLevel":1,"provides":["locales"]}""",
                "locales/fr.json" to """{"language_title":"Langue","locale_pack_option":"%1${'$'}d"}""",
            ), id)
            val manager = PluginManager(activity)
            lateinit var scope: CoroutineScope
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                scope = rememberCoroutineScope()
                LaunchedEffect(manager) { manager.restore() }
                ProvideLocalePacks(manager) {
                    val strings = uiStrings()
                    Column {
                        AppLanguageSetting()
                        Text("title=" + strings.get(R.string.language_title))
                        Text("fallback=" + strings.get(R.string.language_en))
                        Text("format=" + strings.get(R.string.locale_pack_option, "a", "b"))
                    }
                }
            }
            fun awaitText(text: String) = rule.waitUntil(10_000) {
                rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
            val option = rule.onNodeWithText(id, substring = true)
            val builtin = "title=" + activity.getString(R.string.language_title)
            val optionText = activity.getString(R.string.locale_pack_option, java.util.Locale.FRENCH.getDisplayName(java.util.Locale.FRENCH), id)
            awaitText(optionText)
            awaitText(builtin)
            option.performClick()
            awaitText("title=Langue")
            rule.onNodeWithText("format=a (b)").assertExists()
            rule.onNodeWithText("fallback=" + activity.getString(R.string.language_en)).assertExists()
            rule.runOnIdle { scope.launch { manager.setDataEnabled(id, false) } }
            awaitText(builtin)
            option.assertDoesNotExist()
            rule.runOnIdle { scope.launch { manager.setDataEnabled(id, true) } }
            awaitText(optionText)
            option.performClick()
            awaitText("title=Langue")
            rule.runOnIdle { scope.launch { manager.uninstallData(id) } }
            awaitText(builtin)
            option.assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
