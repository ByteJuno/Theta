package io.github.bytejuno.thetacore.chat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.SessionPreview
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class,sdk=[33],qualifiers="en-w360dp-h640dp-mdpi")
class ChatSessionMenuTest {
    @get:Rule val rule=createEmptyComposeRule()
    private fun actions()=ChatUiActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
        {_,_,_->},{_,_,_->},{_,_,_,_->},{_,_,_->},{_,_->null},{_,_->null})
    private fun exercise(scale:Float,dark:Boolean) {
        val controller=Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity=controller.get(); val view=ComposeView(activity);activity.setContentView(view)
            var entry by mutableStateOf(SessionPreview("s","Default"))
            var enabled by mutableStateOf(true)
            var exported=false;var deleted=false;var saved=false
            val actions=actions().copy(renameSession={id,title->assertEquals("s",id);saved=true;entry=entry.copy(customTitle=title)},
                pinSession={id,pin->assertEquals("s",id);entry=entry.copy(pinned=pin)},exportSession={exported=it=="s"})
            view.setContent { CompositionLocalProvider(LocalDensity provides Density(1f,scale)) {
                MaterialTheme(colorScheme=if(dark) darkColorScheme() else lightColorScheme()) {
                    Box(Modifier.fillMaxSize()) { ChatSessionMenu(entry,enabled,actions){deleted=true} }
                }
            } }
            fun node(id:Int)=rule.onNodeWithText(activity.getString(id))
            fun menu()=rule.onNodeWithContentDescription(activity.getString(R.string.session_more)).performClick()
            menu();node(R.string.session_rename).performClick()
            node(R.string.session_save).assertIsNotEnabled()
            rule.onNode(hasSetTextAction()).performTextReplacement("   ")
            node(R.string.session_save).assertIsNotEnabled()
            rule.onNode(hasSetTextAction()).performTextReplacement("中文 Session title")
            node(R.string.session_save).assertIsEnabled().performClick()
            rule.runOnIdle{assertTrue(saved);assertEquals("中文 Session title",entry.title)}
            menu();node(R.string.session_rename).performClick();node(R.string.session_title_reset).performScrollTo().performClick()
            rule.runOnIdle{assertNull(entry.customTitle)}
            menu();node(R.string.session_pin).performClick();rule.runOnIdle{assertTrue(entry.pinned)}
            menu();node(R.string.session_unpin).performClick();rule.runOnIdle{assertFalse(entry.pinned)}
            menu();node(R.string.session_export).performClick();rule.runOnIdle{assertTrue(exported)}
            menu();node(R.string.chat_delete_session).performClick();rule.runOnIdle{assertTrue(deleted);enabled=false}
            rule.onNodeWithContentDescription(activity.getString(R.string.session_more)).assertIsNotEnabled()
        } finally {controller.pause().stop().destroy()}
    }
    @Test fun englishMenuRenameValidationAndActions()=exercise(1f,false)
    @Test @Config(qualifiers="zh-w320dp-h640dp-mdpi")
    fun chineseLargeTextDarkMenuAndResetRemainReachable()=exercise(2f,true)
}
