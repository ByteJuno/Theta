package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.app.Application
import android.content.ClipData
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33, 34, 35, 36])
class VirtualDisplayClipboardTest {
    @Test fun platformClipboardAbiInitializesAndUsesMatchingWriteReadArguments() {
        VirtualDisplayInput() // The daemon validates all input signatures before allocating a display.
        val api = Class.forName("android.content.IClipboard")
        val clip = ClipData.newPlainText("Theta", "private text")
        var written: ClipData? = null
        var writes = 0; var reads = 0
        val service = Proxy.newProxyInstance(api.classLoader, arrayOf(api)) { _, method, args ->
            when (method.name) {
                "setPrimaryClip", "getPrimaryClip" -> {
                    val tail = if (method.name == "setPrimaryClip") args!!.drop(1) else args!!.toList()
                    assertEquals(if (android.os.Build.VERSION.SDK_INT == 33) listOf("com.android.shell", 0)
                        else listOf("com.android.shell", null, 0, 0), tail)
                    if (method.name == "setPrimaryClip") { written = args[0] as ClipData; writes++; null }
                    else { reads++; written }
                }
                else -> error("Unexpected clipboard method")
            }
        }
        assertSame(clip, VirtualDisplayClipboard(api, service).writeAndRead(clip))
        assertEquals(1, writes); assertEquals(1, reads)
    }

    interface UnknownClipboard {
        fun setPrimaryClip(clip: ClipData, packageName: String, userId: Long)
        fun getPrimaryClip(packageName: String, userId: Long): ClipData?
    }
    @Test fun unknownAbiIsRejectedBeforeAnyBinderWrite() {
        val error = assertThrows(VirtualDisplayFailure::class.java) { VirtualDisplayClipboard(UnknownClipboard::class.java, null) }
        assertEquals("UNSUPPORTED_CLIPBOARD_SIGNATURE", error.code)
        assertFalse(error.mayHaveExecuted)
    }

    object FakeInputManagerGlobal {
        @JvmStatic fun getInstance(): Any = this
    }

    object FakeLegacyInputManager {
        @JvmStatic fun getInstance(): Any = this
    }

    object FakeInputManagerWithoutGetInstance

    @Test fun resolvesInputManagerGlobalBeforeLegacyInputManagerAndFailsClosedIfAbsent() {
        val global = resolveInputManagerTarget { name ->
            when (name) {
                "android.hardware.input.InputManagerGlobal" -> FakeInputManagerGlobal::class.java
                "android.hardware.input.InputManager" -> FakeInputManagerWithoutGetInstance::class.java
                else -> throw ClassNotFoundException(name)
            }
        }
        assertEquals(FakeInputManagerGlobal::class.java, global.first)
        assertSame(FakeInputManagerGlobal, global.second)

        val legacy = resolveInputManagerTarget { name ->
            when (name) {
                "android.hardware.input.InputManager" -> FakeLegacyInputManager::class.java
                else -> throw ClassNotFoundException(name)
            }
        }
        assertEquals(FakeLegacyInputManager::class.java, legacy.first)
        assertSame(FakeLegacyInputManager, legacy.second)

        val missing = assertThrows(VirtualDisplayFailure::class.java) {
            resolveInputManagerTarget { throw ClassNotFoundException(it) }
        }
        assertEquals("UNSUPPORTED_INPUT_SIGNATURE", missing.code)
    }

    @Test fun rootDaemonCommandPreservesAllowlistedAndroidRuntimeVarsOnly() {
        val command = virtualDisplayDaemonCommand(
            "/data/app/base.apk",
            mapOf(
                "ANDROID_ROOT" to "/system",
                "ANDROID_DATA" to "/data",
                "BOOTCLASSPATH" to "/apex/com.android.art/javalib/core-oj.jar:/system/framework/framework.jar",
                "SECRET_TOKEN" to "must-not-leak",
            ),
        )
        assertTrue(command.contains("ANDROID_ROOT='/system'"))
        assertTrue(command.contains("ANDROID_DATA='/data'"))
        assertTrue(command.contains("BOOTCLASSPATH='/apex/com.android.art/javalib/core-oj.jar:/system/framework/framework.jar'"))
        assertTrue(command.contains("CLASSPATH='/data/app/base.apk'"))
        assertFalse(command.contains("SECRET_TOKEN"))
        assertFalse(command.contains("must-not-leak"))

        val fallback = virtualDisplayDaemonCommand("/data/app/base.apk", emptyMap())
        assertTrue(fallback.contains("ANDROID_ROOT='/system'"))
        assertTrue(fallback.contains("ANDROID_DATA='/data'"))
    }
}
