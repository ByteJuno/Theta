package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import io.github.bytejuno.thetacore.provider.ModelSelectionState
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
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
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h760dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SessionGroupDrawerTest {
    @get:Rule val rule = createEmptyComposeRule()
    private fun actions() = ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        { _, _, _ -> }, { _, _, _ -> }, { _, _, _, _ -> }, { _, _, _ -> }, { _, _ -> null }, { _, _ -> null })

    @Test fun groupDrawerEnglishLight() = groupDrawer(1f)

    @Test @Config(qualifiers = "zh-w320dp-h640dp-mdpi")
    fun groupDrawerChineseLargeDark() = groupDrawer(1.5f)

    private fun groupDrawer(scale: Float) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val view = ComposeView(activity)
            activity.setContentView(view)
            var rows by mutableStateOf(listOf(SessionPreview("one", "History")))
            var groups by mutableStateOf(emptyList<SessionGroup>())
            var filter by mutableStateOf<SessionGroupFilter>(SessionGroupFilter.All)
            val callbacks = actions().copy(
                createGroup = { name, session ->
                    groups = listOf(SessionGroup("folder", name, 0, 0))
                    rows = rows.map { if (it.sessionId == session) it.copy(groupId = "folder") else it }
                }, selectGroup = { filter = it },
                assignSessionGroup = { id, group -> rows = rows.map { if (it.sessionId == id) it.copy(groupId = group) else it } },
                deleteGroup = { groups = emptyList(); rows = rows.map { it.copy(groupId = null) }; filter = SessionGroupFilter.All })
            view.setContent {
                val visible = rows.filter { row -> when (val selected = filter) {
                    SessionGroupFilter.All -> true
                    SessionGroupFilter.Ungrouped -> row.groupId == null
                    is SessionGroupFilter.Group -> row.groupId == selected.groupId
                } }
                val state = ChatState(loading = false, sessions = visible, groups = groups, selectedGroup = filter)
                CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                    ThetaTheme(systemDark = scale > 1f) {
                        DefaultChatSurface(ChatUiSnapshot(state, ModelSelectionState(), ChatApprovalSettings(mode = ApprovalMode.BALANCED),
                            ChatPersonaState(busy = false), "", ChatDraftSnapshot("", emptyList(), null), 0), callbacks)
                    }
                }
            }
            fun text(id: Int) = rule.onNodeWithText(activity.getString(id))
            fun icon(id: Int) = rule.onNodeWithContentDescription(activity.getString(id))
            fun move() {
                icon(R.string.session_more).performScrollTo().performClick()
                text(R.string.session_group_move).performClick()
            }
            icon(R.string.chat_open_drawer).performClick()
            text(R.string.session_group_all).assertDoesNotExist()
            move()
            text(R.string.session_group_create_move).performClick()
            rule.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextReplacement("Work")
            text(R.string.session_save).performClick()
            rule.runOnIdle { assertEquals("folder", rows.single().groupId) }
            text(R.string.session_group_ungrouped).performClick()
            rule.onNodeWithText("History").assertDoesNotExist()
            rule.onNodeWithText("Work").performScrollTo().performClick()
            rule.onNodeWithText("History").performScrollTo().assertIsDisplayed()
            System.getenv("THETA_UI_EVIDENCE")?.let { directory ->
                val image = File(directory, "session-group-drawer-$scale.png")
                image.parentFile!!.mkdirs()
                image.outputStream().use {
                    check(rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            move()
            rule.onNode(hasText(activity.getString(R.string.session_group_ungrouped)) and hasAnyAncestor(isDialog())).performClick()
            rule.onNodeWithText("History").assertDoesNotExist()
            text(R.string.session_group_ungrouped).performClick()
            move()
            rule.onNode(hasText("Work") and hasAnyAncestor(isDialog())).performClick()
            rule.runOnIdle { assertEquals("folder", rows.single().groupId) }
            rule.onNodeWithText("Work").performScrollTo().performClick()
            icon(R.string.session_group_manage).performClick()
            rule.onNodeWithContentDescription(activity.getString(R.string.session_group_delete_named, "Work")).performClick()
            rule.onNodeWithText(activity.getString(R.string.session_group_delete_message, "Work")).assertIsDisplayed()
            rule.onNode(hasText(activity.getString(R.string.session_group_delete)) and hasClickAction()).performClick()
            rule.onNodeWithText("History").assertIsDisplayed()
            text(R.string.session_group_all).assertDoesNotExist()
        } finally { controller.pause().stop().destroy() }
    }
}
