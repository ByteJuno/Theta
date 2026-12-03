package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.app.Application
import android.util.AtomicFile
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class VirtualDisplayPreferencesTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun existingFormatPersistsAndCorruptionDefaultsOff() {
        val dir = temp.newFolder().toPath(); val file = dir.resolve("virtual-display.preference")
        val store = VirtualDisplayPreferences(dir)
        assertFalse(store.read())
        Files.writeString(file, "true\n")
        assertTrue(store.read())
        store.write(false); assertFalse(VirtualDisplayPreferences(dir).read())
        store.write(true); assertTrue(VirtualDisplayPreferences(dir).read())
        Files.writeString(file, "true\ninvalid"); assertFalse(store.read())
        store.write(false); assertFalse(store.read())
        Files.list(dir).use { assertEquals(1, it.count()) }
    }
    @Test fun interruptedAtomicWritePreservesCommittedPreferenceAndLegacyBackup() {
        val dir = temp.newFolder().toPath(); val file = dir.resolve("virtual-display.preference")
        val store = VirtualDisplayPreferences(dir); store.write(true)
        val atomic = AtomicFile(file.toFile())
        val stream = atomic.startWrite(); stream.write("false\n".toByteArray()); atomic.failWrite(stream)
        assertTrue(store.read())
        Files.writeString(dir.resolve("virtual-display.preference.new"), "false\n")
        assertTrue(VirtualDisplayPreferences(dir).read())
        Files.writeString(dir.resolve("virtual-display.preference.bak"), "false\n")
        assertFalse(VirtualDisplayPreferences(dir).read())
    }
    @Test fun basePendingAndBackupSymlinksAreNeverFollowed() {
        assumeTrue(System.getProperty("os.name").orEmpty().startsWith("Linux"))
        for (suffix in listOf("", ".new", ".bak")) {
            val dir = temp.newFolder().toPath(); val target = temp.newFile().toPath()
            Files.writeString(target, "true\n")
            Files.createSymbolicLink(dir.resolve("virtual-display.preference$suffix"), target)
            val store = VirtualDisplayPreferences(dir)
            assertFalse(store.read())
            assertThrows(IllegalStateException::class.java) { store.write(false) }
            assertEquals("true\n", Files.readString(target))
        }
    }
}
