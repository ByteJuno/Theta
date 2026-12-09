package io.github.bytejuno.thetacore.voice

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class DefaultAssistantSettingsTest {
    @Test fun stopsAtFirstAvailableSettingsPage() {
        val context = RuntimeEnvironment.getApplication()
        val actions = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS,
            Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        for (successAt in actions.indices) {
            val launched = mutableListOf<Intent>()
            assertTrue(openDefaultAssistantSettings(context) { intent ->
                launched += intent
                if (launched.lastIndex < successAt) throw ActivityNotFoundException()
            })
            assertEquals(actions.take(successAt + 1), launched.map { it.action })
            launched.forEach { assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, it.flags) }
            if (successAt == 2) assertEquals("package:" + context.packageName, launched.last().data.toString())
        }
    }

    @Test fun reportsFailureWhenNoSettingsPageCanBeOpened() {
        var attempts = 0
        assertFalse(openDefaultAssistantSettings(RuntimeEnvironment.getApplication()) {
            attempts++
            throw SecurityException()
        })
        assertEquals(3, attempts)
    }
}
