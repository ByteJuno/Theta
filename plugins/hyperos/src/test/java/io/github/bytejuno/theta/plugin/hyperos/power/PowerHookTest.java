package io.github.bytejuno.theta.plugin.hyperos.power;

import org.junit.Test;
import static org.junit.Assert.*;

public final class PowerHookTest {
    @Test public void restrictToTwoAssistantShortcuts() {
        for (String source : new String[]{"long_press_power_key", "imperceptible_press_power_key"}) {
            assertTrue(PowerHook.assistant("launch_voice_assistant", source));
            for (String other : new String[]{"sos", "power_menu", "screenshot", null})
                assertFalse(PowerHook.assistant(other, source));
        }
        assertFalse(PowerHook.assistant("launch_voice_assistant", "double_click_power_key"));
        assertFalse(PowerHook.assistant("launch_voice_assistant", null));
    }

    @Test public void failureDoesNotStartCooldown() {
        PowerHook.Gate gate = new PowerHook.Gate();
        assertFalse(gate.dispatch(() -> 100, () -> false));
        assertFalse(gate.dispatch(() -> 101, () -> { throw new SecurityException(); }));
        assertTrue(gate.dispatch(() -> 102, () -> true));
        assertTrue(gate.dispatch(() -> 851, () -> { throw new AssertionError(); }));
        assertFalse(gate.dispatch(() -> 852, () -> false));
        assertFalse(gate.dispatch(() -> 99, () -> false));
    }

    @Test public void inFlightFailureDoesNotConsumeReentrantCall() {
        PowerHook.Gate gate = new PowerHook.Gate();
        assertFalse(gate.dispatch(() -> 40, () -> gate.dispatch(() -> 40, () -> true)));
        assertTrue(gate.dispatch(() -> 40, () -> true));
    }
}
