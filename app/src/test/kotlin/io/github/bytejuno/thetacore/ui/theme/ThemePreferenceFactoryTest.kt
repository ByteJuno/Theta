package io.github.bytejuno.thetacore.ui.theme

import android.app.Application
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ThemePreferenceFactoryTest {
    @Test fun freshInstallUsesBrandButExplicitLegacyAndPersistedChoicesSurvive() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val legacy = context.getSharedPreferences(APPEARANCE_STORE, Context.MODE_PRIVATE)
        assertFalse(themePreferenceStore(context).current().dynamic)
        assertEquals(ThemeMode.SYSTEM, themePreferenceStore(context).current().mode)
        assertTrue(legacy.edit().putBoolean(DYNAMIC_KEY, true).commit())
        assertTrue(themePreferenceStore(context).current().dynamic)
        themePreferenceStore(context).setMode(ThemeMode.DARK)
        assertTrue(legacy.edit().putBoolean(DYNAMIC_KEY, false).commit())
        assertEquals(ThemePreference(ThemeMode.DARK, true), themePreferenceStore(context).current())
    }
}
