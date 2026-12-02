package io.github.bytejuno.thetacore.screen

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AccessibilityEnhancerStoreTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun defaultOffAndAtomicRoundTrip() {
        val store = AccessibilityEnhancerStore(directory.root)
        assertFalse(store.load())
        store.setEnabled(true)
        assertTrue(AccessibilityEnhancerStore(directory.root).load())
        store.setEnabled(false)
        assertFalse(AccessibilityEnhancerStore(directory.root).load())
        assertEquals(listOf(AccessibilityEnhancerStore.FILE_NAME), directory.root.list()!!.toList())
    }

    @Test fun corruptAndOversizedContentsFailClosed() {
        val store = AccessibilityEnhancerStore(directory.root)
        for (text in listOf("broken", "{\"keepAliveEnabled\":\"true\"}", "{\"keepAliveEnabled\":true}\nextra", "x".repeat(4000))) {
            directory.root.resolve(AccessibilityEnhancerStore.FILE_NAME).writeText(text)
            assertFalse(store.load())
        }
    }

    @Test fun stopIsImmediateAndSurvivesReadUntilAnExplicitEnable() {
        val store = AccessibilityEnhancerStore(directory.root)
        store.setEnabled(true)
        store.stopAutomatically()
        assertFalse(store.enabled.value)
        assertFalse(AccessibilityEnhancerStore(directory.root).load())
        store.setEnabled(true)
        assertTrue(store.enabled.value)
    }

    @Test fun unsafePathsDoNotEnableOrOverwriteAnything() {
        val path = directory.root.resolve(AccessibilityEnhancerStore.FILE_NAME)
        path.mkdir()
        val store = AccessibilityEnhancerStore(directory.root)
        assertFalse(store.load())
        assertThrows(java.io.IOException::class.java) { store.setEnabled(true) }
        assertFalse(store.enabled.value)
        assertTrue(Files.isDirectory(path.toPath()))
    }
}
