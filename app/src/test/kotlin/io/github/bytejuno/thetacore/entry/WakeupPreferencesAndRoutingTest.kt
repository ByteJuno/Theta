package io.github.bytejuno.thetacore.entry

import android.app.Application
import android.content.Intent
import android.os.Bundle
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

    @Test fun equalDeliveriesAreIndependentAndConsumptionAfterSaveIsFinal() {
        val pending = PendingWakeup()
        val first = WakeupRequest(1, "voice", autoSend = true, autoStartVoice = true)
        pending.replace(first)
        val next = first.copy()
        pending.replace(next)
        pending.consume(first)
        assertTrue(next === pending.request)
        val state = Bundle().also(pending::save)
        pending.restore(state, null)
        assertEquals(WakeupRequest(1, "voice"), pending.request)
        pending.consume(next)
        assertNotNull(pending.request)
        pending.consume(pending.request)
        pending.restore(state, null)
        assertNull(pending.request)
        pending.save(state)
        assertNull(PendingWakeup().apply { restore(state, null) }.request)
    }

    @Test fun processRestorationCanOnlyPrefillMatchingTextAndCannotAuthorizeAutomation() {
        val original = WakeupRequest(5, "private text", autoSend = true, autoStartVoice = true)
        val state = Bundle()
        PendingWakeup().apply { replace(original); save(state) }
        assertEquals(setOf("quick_entry_is_share", "quick_entry_share_digest", "pending_wakeup_id",
            "pending_wakeup_text_digest"), state.keySet())
        assertEquals(32, state.getByteArray("pending_wakeup_text_digest")?.size)
        fun restored(text: String) = PendingWakeup().apply {
            restore(state, Intent(Intent.ACTION_ASSIST).putExtra(Intent.EXTRA_TEXT, text)
                .putExtra(QuickEntryContract.EXTRA_AUTO_SEND, true)
                .putExtra(QuickEntryContract.EXTRA_AUTO_START_VOICE, true))
        }.request
        assertEquals(WakeupRequest(5, original.initialText), restored("private text"))
        assertEquals(WakeupRequest(5), restored("stale"))
    }

    @Test fun retainedShareWinsOverLaunchIntentAndProcessDeathRequiresTheSameContentAndMetadata() {
        fun share(file: String) = Intent(Intent.ACTION_SEND).setType("image/png")
            .putExtra(Intent.EXTRA_TEXT, "private text")
            .putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse("content://example.files/" + file))
        val latest = share("latest")
        val pending = PendingWakeup()
        val expected = pending.bindShare(null, latest, "app") { "source" }
        val state = Bundle().also(pending::save)
        assertEquals(setOf("quick_entry_is_share", "quick_entry_share_digest"), state.keySet())
        assertEquals(32, state.getByteArray("quick_entry_share_digest")?.size)
        assertTrue(expected === pending.bindShare(state, share("old"), "app") { "other" })
        fun restored(intent: Intent, source: String = "source") =
            requireNotNull(PendingWakeup().bindShare(state, intent, "app") { source })
        assertNotNull(expected?.content)
        assertEquals(expected?.content, restored(latest).content)
        assertNull(restored(share("old")).content)
        assertNull(restored(Intent(latest).putExtra(Intent.EXTRA_SUBJECT, "other")).content)
        assertNull(restored(latest, "other").content)
        assertNull(restored(Intent(Intent.ACTION_ASSIST)).content)
    }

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
