package io.github.bytejuno.theta.plugin.hyperos.search;

import android.content.Intent;
import android.content.pm.PermissionInfo;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SearchHookTest {
    @Test public void separateNavigationHandleAndHome() {
        for (String source : new String[]{"long_press_fullscreen_gesture_line", "two_gesture_long_press"})
            assertEquals(1, SearchHook.entry(Intent.ACTION_ASSIST, "start_screen_recognition", "NavLongPress", source));
        assertEquals(2, SearchHook.entry(Intent.ACTION_ASSIST, "start_screen_recognition", "NavLongPress", "long_press_home_key"));
    }

    @Test public void normalAssistantAndPartialIntentsStayWithXiaoAi() {
        String[] request = {Intent.ACTION_ASSIST, "start_screen_recognition", "NavLongPress", "long_press_home_key"};
        for (int i = 0; i < request.length; i++) {
            for (String other : new String[]{null, "", "launch_voice_assistant", "long_press_power_key"}) {
                String[] fields = request.clone();
                fields[i] = other;
                assertEquals(0, SearchHook.entry(fields[0], fields[1], fields[2], fields[3]));
            }
        }
    }

    @Test public void rejectUnprotectedExternalRequests() {
        assertTrue(SearchHook.protectedService(false, -1));
        assertTrue(SearchHook.protectedService(true, PermissionInfo.PROTECTION_SIGNATURE));
        assertFalse(SearchHook.protectedService(true, -1));
        assertFalse(SearchHook.protectedService(true, PermissionInfo.PROTECTION_NORMAL));
        assertFalse(SearchHook.protectedService(true, PermissionInfo.PROTECTION_DANGEROUS));
    }
}
