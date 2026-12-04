package io.github.bytejuno.thetacore.hook

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import io.github.bytejuno.thetacore.sdk.HookMethodCallback
import io.github.bytejuno.thetacore.sdk.HookStringCallback
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class HookRuntimeAndPolicyTest {
    private val app get() = RuntimeEnvironment.getApplication()

    private fun hookArchive(id: String, version: Long, target: String, entry: String = "sample.HookEntry"): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("assets/theta-hook.json"))
                zip.write("""{"schema":1,"id":"$id","version":$version,"target":"$target","entry":"$entry"}""".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()

    @Test fun targetPolicyAllowsAllValidSystemVendorAndOrdinaryTargets() {
        val allowed = listOf(
            "android",
            "system_server",
            "com.android.systemui",
            "com.android.settings",
            "com.android.phone",
            "com.android.launcher3",
            "com.android.dialer",
            "com.heytap.speechassist",
            "com.miui.voiceassist",
            "com.vendor.app:remote",
            HOOK_TARGET,
        )
        for (target in allowed) {
            HookTargetPolicy.checkTarget(target)
            HookTargetPolicy.check(app, target)
            val descriptor = HookDescriptor.read(hookArchive("test.hook", 1L, target))
            assertEquals(target, descriptor.target)
        }
    }

    @Test fun targetPolicyRejectsMalformedBlankOversizedAndTraversalTargets() {
        val rejected = listOf(
            "",
            "   ",
            "a".repeat(HOOK_TARGET_MAX_LENGTH + 1),
            "../etc/passwd",
            "com.example/evil",
            "com.example\\evil",
            "com.example..evil",
            "com.example\u0000evil",
            "com.example\nevil",
            "com.example.",
            "com.example:",
            "com.example::proc",
            "123.numeric",
            ".leading.dot",
        )
        for (target in rejected) {
            assertThrows("Expected rejection for '$target'", IllegalArgumentException::class.java) {
                HookTargetPolicy.checkTarget(target)
            }
            assertThrows("Expected Context rejection for '$target'", IllegalArgumentException::class.java) {
                HookTargetPolicy.check(app, target)
            }
        }
    }

    @Test fun multiTargetSlotsStayIsolatedAndPreserveS1LegacyKeys() {
        val prefs = app.getSharedPreferences("hook-slots-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val s1 = HookDescriptor("io.github.bytejuno.thetacore.sample.hookfixture", 1, HOOK_TARGET, "sample.S1")
        val xiaobu = HookDescriptor("vendor.xiaobu.wakeup", 2, "com.heytap.speechassist", "vendor.XiaobuHook")
        val sysui = HookDescriptor("system.sysui.tweak", 3, "com.android.systemui", "system.SysUiHook")

        val fileS1 = newHookPayloadName()
        val fileXiaobu = newHookPayloadName()
        val fileSysui = newHookPayloadName()
        val sha = "a".repeat(64)

        assertTrue(HookSlotPreferences.writePublication(prefs, s1, fileS1, sha, 128, "sig1"))
        assertTrue(HookSlotPreferences.writePublication(prefs, xiaobu, fileXiaobu, sha, 256, ""))
        assertTrue(HookSlotPreferences.writePublication(prefs, sysui, fileSysui, sha, 512, "sig3"))

        // S1 legacy keys remain intact for HOOK_TARGET.
        assertTrue(prefs.getBoolean("enabled", false))
        assertNotNull(prefs.getString("selection", null))
        assertEquals(setOf(fileS1, fileXiaobu, fileSysui), readSelectedRemoteFiles(prefs))

        // Disabling xiaobu does NOT disable HOOK_TARGET or SystemUI.
        assertTrue(HookSlotPreferences.writeTargetEnabled(prefs, "com.heytap.speechassist", false))
        assertFalse(readHookSlotRaw(prefs, "com.heytap.speechassist")!!.second)
        assertTrue(readHookSlotRaw(prefs, HOOK_TARGET)!!.second)
        assertTrue(prefs.getBoolean("enabled", false))
        assertTrue(readHookSlotRaw(prefs, "com.android.systemui")!!.second)

        // Disabling HOOK_TARGET updates both slot and legacy S1 key without affecting SystemUI.
        assertTrue(HookSlotPreferences.writeTargetEnabled(prefs, HOOK_TARGET, false))
        assertFalse(readHookSlotRaw(prefs, HOOK_TARGET)!!.second)
        assertFalse(prefs.getBoolean("enabled", true))
        assertTrue(readHookSlotRaw(prefs, "com.android.systemui")!!.second)

        // Global disable turns off every target slot and legacy S1 key.
        assertTrue(HookSlotPreferences.writeTargetEnabled(prefs, "com.heytap.speechassist", true))
        assertTrue(HookSlotPreferences.writeGlobalDisable(prefs))
        assertFalse(prefs.getBoolean("enabled", true))
        for (target in listOf(HOOK_TARGET, "com.heytap.speechassist", "com.android.systemui")) {
            assertFalse(readHookSlotRaw(prefs, target)!!.second)
        }

        // Payload retention protects all three targets' selected files while cleaning obsolete ones.
        val obsolete = newHookPayloadName()
        val files = linkedSetOf(fileS1, fileXiaobu, fileSysui, obsolete, "unrelated.bin")
        val directory = object : HookPayloadDirectory {
            override fun list() = files.toList()
            override fun selected() = fileS1
            override fun selectedFiles() = readSelectedRemoteFiles(prefs)
            override fun delete(name: String) { files.remove(name) }
        }
        HookPayloadRetention(directory).clean()
        assertEquals(setOf(fileS1, fileXiaobu, fileSysui, "unrelated.bin"), files)
    }

    @Test fun beforeAndAfterMethodInterceptorsSupportArgsMutationEarlyReturnDisableAndCircuitBreaker() {
        var enabled = true
        var tripped = 0
        val breaker = HookCircuitBreaker(threshold = 3) {
            tripped++
            enabled = false
        }

        // beforeMethod: mutate args
        var receivedArgs: Array<Any?> = emptyArray()
        val mutatedResult = HookMethodInterceptors.invokeBeforeMethod(
            isEnabled = { enabled },
            breaker = breaker,
            callback = HookMethodCallback { call -> call.args[0] = "rewritten" },
            thisObject = "receiver",
            originalArgs = arrayOf("original", 42),
            proceed = { args -> receivedArgs = args; "ok:${args[0]}" },
        )
        assertEquals("ok:rewritten", mutatedResult)
        assertArrayEquals(arrayOf<Any?>("rewritten", 42), receivedArgs)

        // beforeMethod: returnEarly skips proceed()
        var proceeded = false
        val earlyResult = HookMethodInterceptors.invokeBeforeMethod(
            isEnabled = { enabled },
            breaker = breaker,
            callback = HookMethodCallback { call -> call.returnEarly("intercepted") },
            thisObject = null,
            originalArgs = arrayOf("arg"),
            proceed = { proceeded = true; "original" },
        )
        assertFalse(proceeded)
        assertEquals("intercepted", earlyResult)

        // afterMethod: replace result
        val afterResult = HookMethodInterceptors.invokeAfterMethod(
            isEnabled = { enabled },
            breaker = breaker,
            callback = HookMethodCallback { call -> call.result = "${call.result}+after" },
            thisObject = null,
            originalArgs = emptyArray(),
            proceed = { "base" },
        )
        assertEquals("base+after", afterResult)

        // Disabled hook immediately passes through original method without running callback
        enabled = false
        var callbackInvoked = false
        val passThroughBefore = HookMethodInterceptors.invokeBeforeMethod(
            isEnabled = { enabled },
            breaker = breaker,
            callback = HookMethodCallback { callbackInvoked = true; it.returnEarly("wrong") },
            thisObject = null,
            originalArgs = arrayOf("raw"),
            proceed = { args -> "direct:${args[0]}" },
        )
        val passThroughAfter = HookMethodInterceptors.invokeAfterMethod(
            isEnabled = { enabled },
            breaker = breaker,
            callback = HookMethodCallback { callbackInvoked = true; it.result = "wrong" },
            thisObject = null,
            originalArgs = emptyArray(),
            proceed = { "directAfter" },
        )
        assertFalse(callbackInvoked)
        assertEquals("direct:raw", passThroughBefore)
        assertEquals("directAfter", passThroughAfter)

        // Consecutive faults reset on success and trip circuit breaker at 3 consecutive exceptions
        enabled = true
        repeat(2) {
            val out = HookMethodInterceptors.invokeAfterString(
                isEnabled = { enabled },
                breaker = breaker,
                callback = HookStringCallback { error("boom") },
                proceed = { "safe" },
            )
            assertEquals("safe", out)
        }
        assertTrue(enabled)
        assertEquals(0, tripped)
        // One clean invocation resets consecutive counter.
        val clean = HookMethodInterceptors.invokeAfterString(
            isEnabled = { enabled },
            breaker = breaker,
            callback = HookStringCallback { "$it!" },
            proceed = { "ok" },
        )
        assertEquals("ok!", clean)
        // Now 3 consecutive exceptions trip the breaker.
        repeat(3) {
            val out = HookMethodInterceptors.invokeBeforeMethod(
                isEnabled = { enabled },
                breaker = breaker,
                callback = HookMethodCallback { throw IllegalStateException("broken") },
                thisObject = null,
                originalArgs = arrayOf("v"),
                proceed = { "orig" },
            )
            assertEquals("orig", out)
        }
        assertEquals(1, tripped)
        assertFalse(enabled)
    }

    @Test fun originalMethodExceptionsAreNeverSwallowed() {
        val breaker = HookCircuitBreaker(threshold = 3) {}
        assertThrows(IllegalArgumentException::class.java) {
            HookMethodInterceptors.invokeAfterMethod(
                isEnabled = { true },
                breaker = breaker,
                callback = HookMethodCallback { },
                thisObject = null,
                originalArgs = emptyArray(),
                proceed = { throw IllegalArgumentException("target failure") },
            )
        }
    }

    private open class BaseSample {
        fun inherited(count: Int, labels: Array<String>): String = "$count:${labels.size}"
    }

    private class ChildSample : BaseSample() {
        fun primitiveArgs(flag: Boolean, nums: IntArray): Int = if (flag) nums.size else 0
    }

    @Test fun resolveHookMethodHandlesPrimitivesArraysAndSuperclasses() {
        val loader = ChildSample::class.java.classLoader!!
        val inherited = resolveHookMethod(loader, ChildSample::class.java.name, "inherited", listOf("int", "java.lang.String[]"))
        assertEquals("inherited", inherited.name)
        val primitive = resolveHookMethod(loader, ChildSample::class.java.name, "primitiveArgs", listOf("boolean", "int[]"))
        assertEquals("primitiveArgs", primitive.name)
    }

    @Test fun launchThetaWakeupBuildsExplicitAssistIntentWithExtras() {
        val launched = mutableListOf<Intent>()
        val recorder = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                launched += intent
            }
        }
        assertFalse(launchThetaWakeupFromContext("not-a-context"))
        assertTrue(launchThetaWakeupFromContext(recorder, initialText = "check weather", autoSend = true))
        val intent = launched.single()
        assertEquals(Intent.ACTION_ASSIST, intent.action)
        assertEquals(THETA_PACKAGE_NAME, intent.`package`)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals("check weather", intent.getStringExtra(QuickEntryContract.EXTRA_INITIAL_TEXT))
        assertTrue(intent.getBooleanExtra(QuickEntryContract.EXTRA_AUTO_SEND, false))
    }
}
