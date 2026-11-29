package io.github.bytejuno.thetacore.plugin

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.AppLanguageSetting
import io.github.bytejuno.thetacore.DataInstallDetails
import io.github.bytejuno.thetacore.LocalePackPreference
import io.github.bytejuno.thetacore.ProvideLocalePacks
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Rule
import org.junit.Assert.assertNull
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
        val imports = Files.createTempDirectory("locale-import").toFile()
        try {
            val activity = controller.get()
            val id = "test.locales"
            fun archive(version: Int): Uri {
                val file = imports.resolve("language-$version.zip")
                val entries = mapOf(
                    "theta-plugin.json" to """{"schema":1,"type":"data","id":"$id","name":"French","version":"$version","versionCode":$version,"apiLevel":1,"provides":["locales"]}""",
                    "lang/fr.json" to """{"language_title":"Langue","author_unverified":"Custom identity","data_acknowledgement":"Custom consent","locale_pack_option":"%1${'$'}d"}""",
                )
                ZipOutputStream(file.outputStream()).use { zip ->
                    for ((path, text) in entries) {
                        zip.putNextEntry(ZipEntry(path))
                        zip.write(text.toByteArray())
                        zip.closeEntry()
                    }
                }
                return Uri.fromFile(file)
            }
            val manager = PluginManager(activity)
            val showSettings = mutableStateOf(true)
            lateinit var scope: CoroutineScope
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                scope = rememberCoroutineScope()
                val nextImport = remember { mutableStateOf<StagedPluginData?>(null) }
                LaunchedEffect(manager) {
                    val session = PluginImportSession()
                    try {
                        val staged = requireNotNull(manager.stageData(archive(1), session))
                        manager.installData(session, staged, staged.sha256, true)
                    } finally { manager.discardImport(session) }
                    val update = PluginImportSession()
                    try {
                        nextImport.value = requireNotNull(manager.stageData(archive(2), update))
                        kotlinx.coroutines.awaitCancellation()
                    } finally { manager.closeImport(update) }
                }
                if (showSettings.value) ProvideLocalePacks(manager) {
                    val strings = uiStrings()
                    Column {
                        AppLanguageSetting()
                        nextImport.value?.let { DataInstallDetails(it, false) {} }
                        Text("fallback=" + strings.get(R.string.language_en))
                        Text("format=" + strings.get(R.string.locale_pack_option, "a", "b"))
                    }
                }
            }
            fun awaitText(text: String) = rule.waitUntil(10_000) {
                rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
            val builtin = activity.getString(R.string.language_title)
            val optionText = activity.getString(R.string.locale_pack_option, java.util.Locale.FRENCH.getDisplayName(java.util.Locale.FRENCH), id)
            val option = rule.onNodeWithText(optionText)
            awaitText(optionText)
            awaitText(builtin)
            option.performClick()
            awaitText("Langue")
            awaitText(activity.getString(R.string.author_unverified))
            rule.onNodeWithText(activity.getString(R.string.data_acknowledgement)).assertExists()
            rule.onNodeWithText("Custom identity").assertDoesNotExist()
            rule.onNodeWithText("Custom consent").assertDoesNotExist()
            rule.onNodeWithText("format=a (b)").assertExists()
            rule.onNodeWithText("fallback=" + activity.getString(R.string.language_en)).assertExists()
            rule.runOnIdle { scope.launch { manager.setDataEnabled(id, false) } }
            rule.waitUntil(10_000) { rule.onAllNodesWithText(optionText).fetchSemanticsNodes().isEmpty() }
            awaitText(builtin)
            option.assertDoesNotExist()
            rule.runOnIdle { scope.launch { manager.setDataEnabled(id, true) } }
            awaitText(optionText)
            rule.onNodeWithText(builtin).assertExists()
            assertNull(LocalePackPreference(activity).selected)
            option.performClick()
            awaitText("Langue")

            rule.runOnIdle { showSettings.value = false }
            rule.onNodeWithText("Langue").assertDoesNotExist()
            rule.runOnIdle {
                scope.launch {
                    manager.setDataEnabled(id, false)
                    manager.setDataEnabled(id, true)
                    assertNull(LocalePackPreference(activity).selected)
                    showSettings.value = true
                }
            }
            awaitText(optionText)
            rule.onNodeWithText(builtin).assertExists()
            option.performClick()
            awaitText("Langue")
            rule.runOnIdle { showSettings.value = false }
            rule.onNodeWithText("Langue").assertDoesNotExist()
            rule.runOnIdle {
                scope.launch {
                    manager.uninstallData(id)
                    assertNull(LocalePackPreference(activity).selected)
                    showSettings.value = true
                }
            }
            awaitText(builtin)
            option.assertDoesNotExist()
        } finally {
            controller.pause().stop().destroy()
            imports.deleteRecursively()
        }
    }
}
