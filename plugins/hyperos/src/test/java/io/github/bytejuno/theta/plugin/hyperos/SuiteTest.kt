package io.github.bytejuno.theta.plugin.hyperos

import io.github.bytejuno.theta.plugin.hyperos.HyperOsHook.Feature
import org.junit.Assert.*
import org.junit.Test

class SuiteTest {
    @Test fun dispatchOnlyDeclaredScopes() {
        for (target in listOf("system", "android", "system_server")) assertEquals(Feature.POWER, Feature.forTarget(target))
        assertEquals(Feature.SEARCH, Feature.forTarget("com.miui.voiceassist"))
        assertNull(Feature.forTarget("com.android.systemui"))
        assertNull(Feature.forTarget("com.miui.voiceassist.fake"))
    }

    @Test fun independentSwitchesAndReadback() {
        assertNotEquals(Feature.SEARCH.readCommand(), Feature.POWER.readCommand())
        for (feature in Feature.values()) {
            for (on in listOf(true, false)) {
                val value = if (on) 1 else 0
                assertEquals(feature.readCommand().replace(" get ", " put ") + " $value && " +
                    feature.readCommand(), feature.updateCommand(on))
            }
        }
    }

    @Test fun requireExactReadback() {
        assertTrue(switchValue("1\n"))
        assertFalse(switchValue("null"))
        assertFalse(switchValue("0"))
        for (raw in listOf("error", "", "1\n0", "true")) assertTrue(runCatching { switchValue(raw) }.isFailure)
    }
}
