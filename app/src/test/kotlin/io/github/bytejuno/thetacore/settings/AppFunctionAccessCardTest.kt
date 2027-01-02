package io.github.bytejuno.thetacore.settings

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.appfunctions.appFunctionAccess
import io.github.bytejuno.thetacore.appfunctions.setFunctionAccess
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class AppFunctionAccessCardTest {
    @get:Rule val rule = createEmptyComposeRule()

    @Test fun discoveryOnlyNamesTheMissingExecutionPermission() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.setFunctionAccess(write = false, enabled = true)
            assertTrue(activity.appFunctionAccess(write = false))
            assertFalse(activity.appFunctionAccess(write = true))

            activity.setContentView(ComposeView(activity).apply {
                setContent { ThetaTheme { AppFunctionAccessCard() } }
            })

            rule.onNodeWithText(activity.getString(R.string.app_functions_unavailable)).assertIsDisplayed()
            rule.onNodeWithText(activity.getString(R.string.app_functions_discover)).assertIsEnabled()
            rule.onNodeWithText(activity.getString(R.string.app_functions_allow)).assertIsNotEnabled()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
