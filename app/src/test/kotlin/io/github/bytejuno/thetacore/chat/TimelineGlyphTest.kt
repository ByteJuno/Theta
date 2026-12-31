package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.R
import org.junit.Assert.*
import org.junit.Test

class TimelineGlyphTest {
    @Test fun actionsHaveDistinctMarksAndThetaGlyphsKeepTheirIdentity() {
        val actions = listOf("screen_observe", "screen_tap", "screen_swipe", "screen_input_text",
            "screen_wait", "device_status", "fs_read", "fs_write", "fs_grep", "app_list")
        assertEquals(actions.size, actions.map { timelineToolIconRes("host/$it") }.toSet().size)
        assertEquals(R.drawable.ic_step_tap, timelineToolIconRes("host/screen_tap_element"))
        assertEquals(R.drawable.ic_theta_terminal, timelineToolIconRes("host/terminal_exec"))
        assertEquals(R.drawable.ic_theta_agent, timelineToolIconRes("host/subagent_run"))
        assertEquals(R.drawable.ic_theta_image_create, timelineToolIconRes("host/generate_image"))
        assertEquals(R.drawable.ic_settings_memory, timelineToolIconRes("host/memory_save"))
        assertEquals(R.drawable.ic_chat_task, timelineToolIconRes(null))
    }
}
