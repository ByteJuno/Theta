package io.github.bytejuno.thetacore.screen

import android.app.Application
import android.util.AtomicFile
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

internal fun requireAccessibilityAtomicReplacement() = assumeFalse(
    "Android AtomicFile uses POSIX File.renameTo replacement; run these cases on Linux",
    System.getProperty("os.name").orEmpty().startsWith("Windows"),
)

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class AccessibilityEnhancerStoreTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun defaultOffAndAtomicRoundTrip() {
        requireAccessibilityAtomicReplacement()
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
        requireAccessibilityAtomicReplacement()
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

    @Test fun interruptedAtomicWriteKeepsTheLastCommittedPreference() {
        requireAccessibilityAtomicReplacement()
        val store = AccessibilityEnhancerStore(directory.root)
        store.setEnabled(false)
        val atomic = AtomicFile(directory.root.resolve(AccessibilityEnhancerStore.FILE_NAME))
        atomic.startWrite().use { it.write("{\"keepAliveEnabled\":true}\n".toByteArray()) }
        assertFalse(store.load())
        assertFalse(directory.root.resolve(AccessibilityEnhancerStore.FILE_NAME + ".new").exists())
        store.setEnabled(true)
        val pending = atomic.startWrite()
        pending.write("{\"keepAliveEnabled\":false}\n".toByteArray())
        atomic.failWrite(pending)
        assertTrue(store.load())
    }

    @Test fun legacyBackupRecoveryPreservesFormatAndImmediateOptOut() {
        requireAccessibilityAtomicReplacement()
        val store = AccessibilityEnhancerStore(directory.root)
        val path = directory.root.resolve(AccessibilityEnhancerStore.FILE_NAME)
        directory.root.resolve(AccessibilityEnhancerStore.FILE_NAME + ".bak")
            .writeText("{\"keepAliveEnabled\":true}\n")
        assertTrue(store.load())
        assertEquals("{\"keepAliveEnabled\":true}\n", path.readText())
        store.stopAutomatically()
        assertFalse(store.load())
        store.setEnabled(false)
        assertEquals("{\"keepAliveEnabled\":false}\n", path.readText())
    }

    @Test fun unsafeAtomicSidecarsFailClosedAndCannotUndoOptOut() {
        for (suffix in listOf(".new", ".bak")) {
            val root = directory.newFolder()
            val store = AccessibilityEnhancerStore(root)
            store.setEnabled(true)
            val sidecar = root.resolve(AccessibilityEnhancerStore.FILE_NAME + suffix)
            sidecar.mkdir()
            assertFalse(store.load())
            assertThrows(java.io.IOException::class.java) { store.setEnabled(false) }
            assertFalse(store.enabled.value)
            assertTrue(AccessibilityEnhancerStore(root).optOutPending.value)
            sidecar.delete()
            assertFalse(store.load())
            store.setEnabled(false)
            assertFalse(AccessibilityEnhancerStore(root).optOutPending.value)
            assertEquals("{\"keepAliveEnabled\":false}\n", root.resolve(AccessibilityEnhancerStore.FILE_NAME).readText())
        }
    }

}
