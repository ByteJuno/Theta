package io.github.bytejuno.thetacore.hook

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class HookRemoveAndPartialScopeTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun removeTargetsDeletesOnlySpecifiedSlotsAndLegacyKeys() {
        val prefs = app.getSharedPreferences("hook-remove-targets-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val multi = HookDescriptor(
            id = "io.example.multi",
            version = 3L,
            target = "system",
            entry = "io.example.Hook",
            targets = listOf("system", "com.heytap.speechassist"),
        )
        val legacy = HookDescriptor(
            id = "io.example.s1",
            version = 1L,
            target = HOOK_TARGET,
            entry = "io.example.S1",
        )
        val fileA = newHookPayloadName()
        val fileB = newHookPayloadName()
        val sha = "a".repeat(64)

        assertTrue(HookSlotPreferences.writePublication(prefs, multi, fileA, sha, 100, "", slotTarget = "system"))
        assertTrue(HookSlotPreferences.writePublication(prefs, multi, fileA, sha, 100, "", slotTarget = "com.heytap.speechassist"))
        assertTrue(HookSlotPreferences.writePublication(prefs, legacy, fileB, sha, 100, ""))

        assertTrue(HookSlotPreferences.removeTargets(prefs, setOf("system", "com.heytap.speechassist")))
        val remaining = readPublishedHooksFromPrefs(prefs)
        assertEquals(listOf(HOOK_TARGET), remaining.map { it.target })
        assertNull(readHookSlotRaw(prefs, "system"))
        assertNull(readHookSlotRaw(prefs, "com.heytap.speechassist"))

        assertTrue(HookSlotPreferences.removeTargets(prefs, setOf(HOOK_TARGET)))
        assertTrue(readPublishedHooksFromPrefs(prefs).isEmpty())
        assertNull(prefs.getString("selection", null))
        assertNull(prefs.getString(HOOK_SLOTS_KEY, null))
    }

    @Test fun removeByIdDeletesLocalRegistrySlots() {
        val multi = HookDescriptor(
            id = "io.example.removable",
            version = 2L,
            target = "system",
            entry = "io.example.Hook",
        )
        HookHost.recordLocalPublishedHookForTest(app, multi, newHookPayloadName(), "b".repeat(64), "")
        assertEquals(multi.id, HookHost.statusForId(multi.id)?.id)
        HookHost.removeById(app, multi.id)
        assertNull(HookHost.statusForId(multi.id))
    }
}
