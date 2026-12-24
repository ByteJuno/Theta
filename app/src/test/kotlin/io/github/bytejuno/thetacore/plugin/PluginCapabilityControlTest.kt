package io.github.bytejuno.thetacore.plugin

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class PluginCapabilityControlTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun capabilityPreferencesPersistAndClearByPluginId() {
        val prefs = app.getSharedPreferences("theta-cap-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val caps = PluginCapabilityPreferences(prefs)

        assertTrue(caps.isToolEnabled("p.one", "search"))
        assertTrue(caps.isAgentHookEnabled("p.one", "hook1"))
        assertTrue(caps.isSlashCommandEnabled("p.one", "cmd1"))
        assertNull(caps.preferredChatSurfaceKey())

        val rev0 = caps.revision
        caps.setToolEnabled("p.one", "search", false)
        caps.setAgentHookEnabled("p.one", "hook1", false)
        caps.setSlashCommandEnabled("p.one", "cmd1", false)
        caps.setToolEnabled("p.two", "keep", false)
        caps.setPreferredChatSurfaceKey("p.one/custom_chat")
        caps.setPreferredSlashCommandOwner("help", "p.one/cmd1")

        assertTrue(caps.revision > rev0)
        assertFalse(caps.isToolEnabled("p.one", "search"))
        assertFalse(caps.isAgentHookEnabled("p.one", "hook1"))
        assertFalse(caps.isSlashCommandEnabled("p.one", "cmd1"))
        assertEquals("p.one/custom_chat", caps.preferredChatSurfaceKey())
        assertEquals("p.one/cmd1", caps.preferredSlashCommandOwner("HELP"))

        // Clearing p.one leaves p.two untouched.
        caps.clearPlugin("p.one")
        assertTrue(caps.isToolEnabled("p.one", "search"))
        assertTrue(caps.isAgentHookEnabled("p.one", "hook1"))
        assertTrue(caps.isSlashCommandEnabled("p.one", "cmd1"))
        assertNull(caps.preferredChatSurfaceKey())
        assertNull(caps.preferredSlashCommandOwner("help"))
        assertFalse(caps.isToolEnabled("p.two", "keep"))
    }
}
