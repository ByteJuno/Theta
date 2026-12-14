package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChatDraftAutosaveTest {
    @get:Rule val rule = createEmptyComposeRule()
    @get:Rule val temp = TemporaryFolder()

    @Test fun typingPausesAndImmediateSessionChangesPersistWithoutStoppingTheActivity() {
        AndroidAgentStore.open(temp.newFolder(), BundledSQLiteDriver()).use { store ->
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
            try {
                val drafts = ChatComposerDrafts { store.composerDrafts }
                val current = mutableStateOf("first")
                var displayed = ""
                listOf("first", "second").forEach { store.createHistory(it).close() }
                val activity = controller.get()
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        val id = current.value
                        AutoSaveChatDraft(drafts, id, drafts[id])
                        SideEffect { displayed = id }
                    }
                })
                rule.waitForIdle()
                rule.mainClock.autoAdvance = false
                rule.runOnIdle { drafts["first"].edit("a") }
                rule.mainClock.advanceTimeBy(240)
                rule.runOnIdle { drafts["first"].edit("ab") }
                rule.mainClock.advanceTimeBy(320)
                assertEquals("", store.composerDrafts.read("first").text)
                rule.mainClock.advanceTimeBy(300)
                rule.waitUntil(5000) { store.composerDrafts.read("first").text == "ab" }
                rule.runOnIdle {
                    drafts["first"].edit("abc")
                    current.value = "second"
                    Snapshot.sendApplyNotifications()
                }
                rule.mainClock.advanceTimeBy(64)
                rule.runOnIdle { assertEquals("second", displayed) }
                val restored = ChatComposerDrafts { store.composerDrafts }
                assertEquals("abc", restored["first"].input)
                assertEquals("", restored["second"].input)
            } finally {
                rule.mainClock.autoAdvance = true
                controller.pause().stop().destroy()
            }
        }
    }
}
