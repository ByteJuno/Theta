package io.github.bytejuno.thetacore.backup

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsDestination
import io.github.bytejuno.thetacore.settings.SettingsHome
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class BackupSettingsUiTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun screen(content: @Composable () -> Unit, check: (ComponentActivity) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply { setContent { MaterialTheme { content() } } })
            rule.waitForIdle(); check(activity)
        } finally { controller.pause().stop().destroy() }
    }
    private fun click(activity: ComponentActivity, id: Int) = rule.onNodeWithText(activity.getString(id)).performScrollTo().performClick()

    @Test fun defaultsAllSelectedAndEmptySelectionDisablesExportAndRestore() {
        var selected by mutableStateOf(BackupSection.entries.toSet())
        var exported: Set<BackupSection>? = null
        var opened = false
        screen({ BackupSettingsContent(selected, false, null, null, { selected = it }, { exported = selected },
            { opened = true }, {}, {}, {}) }) { activity ->
            BackupSection.entries.forEach { section -> rule.onNodeWithText(activity.getString(section.label())).assertIsOn() }
            rule.onNodeWithText(activity.getString(R.string.backup_security)).assertExists()
            click(activity, R.string.backup_export); assertEquals(BackupSection.entries.toSet(), exported)
            click(activity, R.string.backup_open); assertTrue(opened)
            BackupSection.entries.forEach { click(activity, it.label()) }
            rule.onNodeWithText(activity.getString(R.string.backup_export)).assertIsNotEnabled()
            rule.onNodeWithText(activity.getString(R.string.backup_open)).assertIsNotEnabled()
            click(activity, R.string.backup_scripts)
            click(activity, R.string.backup_export); assertEquals(setOf(BackupSection.SCRIPTS), exported)
        }
    }

    @Test fun previewRequiresConfirmationAndRestoresOnlyAvailableSelectedSections() {
        val preview = BackupPreview(BackupManifest(createdAtEpochMs = 1700000000000, appVersion = "1",
            sections = setOf(BackupSection.WORKSPACE, BackupSection.SCRIPTS), files = emptyList()))
        var pending by mutableStateOf<BackupPreview?>(null)
        var restored: Set<BackupSection>? = null
        screen({ BackupSettingsContent(setOf(BackupSection.CONFIG, BackupSection.WORKSPACE), false, null, pending, {}, {},
            { pending = preview }, { pending = null }, { restored = it }, {}) }) { activity ->
            click(activity, R.string.backup_open)
            assertNull(restored)
            rule.onNodeWithText(activity.getString(R.string.backup_confirm_title)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.backup_replace_warning)).assertExists()
            rule.onNodeWithText(activity.getString(R.string.backup_cancel)).performClick()
            assertNull(restored)
            click(activity, R.string.backup_open)
            rule.onNodeWithText(activity.getString(R.string.backup_confirm)).performClick()
            assertEquals(setOf(BackupSection.WORKSPACE), restored)
        }
    }

    @Test fun busyDisablesMutationsAndErrorRemainsVisible() {
        screen({ BackupSettingsContent(BackupSection.entries.toSet(), true, R.string.backup_failed, null, {}, {}, {}, {}, {}, {}) }) { activity ->
            BackupSection.entries.forEach { rule.onNodeWithText(activity.getString(it.label())).assertIsNotEnabled() }
            rule.onNodeWithText(activity.getString(R.string.backup_export)).assertIsNotEnabled()
            rule.onNodeWithText(activity.getString(R.string.backup_failed)).performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun settingsHubEntryNavigatesToBackup() {
        var destination: SettingsDestination? = null
        screen({ SettingsHome({ destination = it }, {}) }) { activity ->
            click(activity, R.string.backup_title)
            assertEquals(SettingsDestination.BACKUP, destination)
        }
    }
}
