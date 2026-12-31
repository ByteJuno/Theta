package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.voice.VoicePreference
import io.github.bytejuno.thetacore.voice.VoiceSettingsContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(application = ThetaApplication::class, shadows = [QuickEntryTestApplication::class], sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class WakeupPreferencesAndRoutingTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun wakeupPreferencesPersistAtomicallyAndFallBackOnCorruption() {
        val dir = Files.createTempDirectory("wakeup-prefs").toFile()
        try {
            val store = WakeupPreferencesStore(dir)
            assertEquals(WakeupPreference(WakeupDestination.QUICK_ASK, false), store.read())

            val saved = store.save(WakeupPreference(WakeupDestination.FULL_CHAT, true))
            assertEquals(WakeupPreference(WakeupDestination.FULL_CHAT, true), saved)
            assertEquals(saved, WakeupPreferencesStore(dir).read())
            assertTrue(dir.listFiles().orEmpty().none { it.name.contains(".tmp.") })

            // Corrupted content falls back gracefully to defaults.
            File(dir, WakeupPreferencesStore.FILE_NAME).writeText("destination=UNKNOWN\nautoStartVoice=maybe\n")
            assertEquals(WakeupPreference(WakeupDestination.QUICK_ASK, false), WakeupPreferencesStore(dir).read())

            // Oversized file falls back gracefully to defaults.
            File(dir, WakeupPreferencesStore.FILE_NAME).writeText("x".repeat(8192))
            assertEquals(WakeupPreference(WakeupDestination.QUICK_ASK, false), WakeupPreferencesStore(dir).read())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun plainWakeupsHonorTheSameDestinationButSharesAndScreenActionsAlwaysReview() {
        val app = RuntimeEnvironment.getApplication()
        val store = WakeupPreferences.inDirectory(app.noBackupFilesDir)
        val original = store.read()
        try {
            store.save(WakeupPreference(WakeupDestination.FULL_CHAT, autoStartVoice = true))
            val launch = QuickEntryContract.shortcutIntent(app)
            assertTrue(QuickEntryContract.followsWakeupDestination(launch))
            assertTrue(QuickEntryContract.followsWakeupDestination(QuickEntryContract.internalIntent(app)))
            assertFalse(QuickEntryContract.followsWakeupDestination(QuickEntryContract.shortcutIntent(app, "explain")))
            assertFalse(QuickEntryContract.followsWakeupDestination(QuickEntryContract.shortcutIntent(app, attachScreenshot = true)))
            assertFalse(QuickEntryContract.followsWakeupDestination(Intent(Intent.ACTION_SEND)))
            val controller = Robolectric.buildActivity(QuickAskActivity::class.java, launch).create()
            try {
                val activity = controller.get()
                assertTrue(activity.isFinishing)
                val forwarded = shadowOf(activity).nextStartedActivity
                assertEquals(QuickEntryContract.ACTION_FULL_CHAT, forwarded.action)
                assertTrue(forwarded.getBooleanExtra(QuickEntryContract.START_NEW, false))
                assertNull(QuickEntryContract.extractWakeupRequest(forwarded, 1))
            } finally { controller.destroy() }
        } finally { store.save(original) }
    }

    @Test fun assistRoutesToFullChatWithForwardedExtrasWhenConfigured() {
        val app = RuntimeEnvironment.getApplication()
        val store = WakeupPreferences.inDirectory(app.noBackupFilesDir)
        store.save(WakeupPreference(WakeupDestination.FULL_CHAT, autoStartVoice = true))
        try {
            val assist = Intent(Intent.ACTION_ASSIST)
                .putExtra(QuickEntryContract.EXTRA_INITIAL_TEXT, "remind me at 8")
                .putExtra(QuickEntryContract.EXTRA_AUTO_SEND, true)
            val controller = Robolectric.buildActivity(QuickAskActivity::class.java, assist).create()
            try {
                val activity = controller.get()
                assertTrue("QuickAskActivity should finish after routing to FULL_CHAT", activity.isFinishing)
                val forwarded = shadowOf(activity).nextStartedActivity
                assertNotNull(forwarded)
                assertEquals(MainActivity::class.java.name, forwarded.component?.className)
                assertEquals(QuickEntryContract.ACTION_FULL_CHAT, forwarded.action)
                assertTrue(forwarded.getBooleanExtra(QuickEntryContract.START_NEW, false))
                assertEquals("remind me at 8", forwarded.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
                assertTrue(forwarded.getBooleanExtra(QuickEntryContract.EXTRA_AUTO_SEND, false))
                assertTrue(forwarded.getBooleanExtra(QuickEntryContract.EXTRA_AUTO_START_VOICE, false))
            } finally {
                controller.destroy()
            }
        } finally {
            store.save(WakeupPreference())
        }
    }

    @Test fun assistStaysInQuickAskByDefaultAndRespectsExtractedWakeupRequest() {
        val app = RuntimeEnvironment.getApplication()
        val store = WakeupPreferences.inDirectory(app.noBackupFilesDir)
        store.save(WakeupPreference(WakeupDestination.QUICK_ASK, autoStartVoice = true))
        try {
            val assist = Intent(Intent.ACTION_ASSIST)
                .putExtra(QuickEntryContract.EXTRA_INITIAL_TEXT, "hello quick")
            val extracted = QuickEntryContract.extractWakeupRequest(assist, requestId = 7, defaultAutoStartVoice = true)
            assertNotNull(extracted)
            assertEquals("hello quick", extracted!!.initialText)
            assertFalse(extracted.autoSend)
            assertTrue(extracted.autoStartVoice)

            val plain = QuickEntryContract.extractWakeupRequest(Intent(Intent.ACTION_ASSIST), requestId = 8, defaultAutoStartVoice = false)
            assertNull(plain)
        } finally {
            store.save(WakeupPreference())
        }
    }

    @Test fun voiceSettingsUpdatesDictationWithoutDuplicatingOrChangingTheDestination() {
        val dir = Files.createTempDirectory("wakeup-settings-ui").toFile()
        val store = WakeupPreferencesStore(dir)
        store.save(WakeupPreference(WakeupDestination.FULL_CHAT))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    val wakeup by store.state.collectAsState()
                    MaterialTheme {
                        VoiceSettingsContent(
                            preference = VoicePreference(),
                            failed = false,
                            update = {},
                            back = {},
                            wakeupPreference = wakeup,
                            onWakeupChange = { store.save(it) },
                        )
                    }
                }
            })
            compose.waitForIdle()
            compose.onNodeWithText(activity.getString(R.string.wakeup_settings_section)).performScrollTo().assertExists()
            compose.onNodeWithText(activity.getString(R.string.wakeup_destination_title)).assertDoesNotExist()
            compose.onNodeWithText(activity.getString(R.string.wakeup_destination_quick_ask)).assertDoesNotExist()
            compose.onNodeWithText(activity.getString(R.string.wakeup_destination_full_chat)).assertDoesNotExist()
            compose.onNodeWithText(activity.getString(R.string.wakeup_auto_voice_title)).performScrollTo().assertIsOff()

            compose.onNodeWithText(activity.getString(R.string.wakeup_auto_voice_title)).performScrollTo().performClick()
            compose.waitForIdle()

            compose.onNodeWithText(activity.getString(R.string.wakeup_auto_voice_title)).assertIsOn()
            assertEquals(WakeupPreference(WakeupDestination.FULL_CHAT, true), WakeupPreferencesStore(dir).read())
        } finally {
            controller.pause().stop().destroy()
            dir.deleteRecursively()
        }
    }
}
