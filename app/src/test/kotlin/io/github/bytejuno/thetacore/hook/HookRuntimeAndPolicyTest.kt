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
import org.junit.Assert.assertNull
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

    @Test fun systemScopeCanonicalizationMapsAndroidAndSystemServerToSystem() {
        assertTrue(HookTargetPolicy.isSystemTarget("system"))
        assertTrue(HookTargetPolicy.isSystemTarget("system_server"))
        assertTrue(HookTargetPolicy.isSystemTarget("android"))
        assertFalse(HookTargetPolicy.isSystemTarget(HOOK_TARGET))
        assertFalse(HookTargetPolicy.isSystemTarget("com.android.systemui"))

        assertEquals("system", HookTargetPolicy.canonicalScopeFor("system"))
        assertEquals("system", HookTargetPolicy.canonicalScopeFor("system_server"))
        assertEquals("system", HookTargetPolicy.canonicalScopeFor("android"))
        assertEquals("com.android.systemui", HookTargetPolicy.canonicalScopeFor("com.android.systemui"))

        assertTrue(HookTargetPolicy.isScopeGranted("android", listOf("system")))
        assertTrue(HookTargetPolicy.isScopeGranted("system_server", listOf("system")))
        assertTrue(HookTargetPolicy.isScopeGranted("system", listOf("android")))
        assertFalse(HookTargetPolicy.isScopeGranted("system", listOf("com.android.systemui")))
        assertFalse(HookTargetPolicy.isScopeGranted("com.android.systemui", listOf("system")))
    }

    @Test fun shouldKeepRunningOnUpdateOnlyAppliesToEnabledSameIdSystemHooks() {
        val sameIdKeep = """{"id":"local.theta.power","version":4,"keepRunningOnUpdate":true}"""
        val sameIdNoFlag = """{"id":"local.theta.power","version":4,"keepRunningOnUpdate":false}"""
        val otherIdKeep = """{"id":"other.power","version":4,"keepRunningOnUpdate":true}"""

        assertTrue(shouldKeepRunningOnUpdate("system", "local.theta.power", sameIdKeep, true))
        assertTrue(shouldKeepRunningOnUpdate("android", "local.theta.power", sameIdKeep, true))
        assertTrue(shouldKeepRunningOnUpdate("system_server", "local.theta.power", sameIdKeep, true))

        assertFalse(shouldKeepRunningOnUpdate("system", "local.theta.power", sameIdKeep, false))
        assertFalse(shouldKeepRunningOnUpdate("system", "local.theta.power", sameIdNoFlag, true))
        assertFalse(shouldKeepRunningOnUpdate("system", "local.theta.power", otherIdKeep, true))
        assertFalse(shouldKeepRunningOnUpdate("system", "local.theta.power", null, true))
        // Never keep running for HOOK_TARGET or ordinary apps.
        assertFalse(shouldKeepRunningOnUpdate(HOOK_TARGET, "local.theta.power", sameIdKeep, true))
        assertFalse(shouldKeepRunningOnUpdate("com.example.app", "local.theta.power", sameIdKeep, true))
    }

    @Test fun runtimeReportRoundTripsAndResolverDistinguishesAllStates() {
        val report = HookRuntimeReport(
            id = "local.theta.power",
            target = "system",
            loadedVersion = 2L,
            state = io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE,
            processName = "system_server",
            pid = 1234,
            bootCount = 10L,
            updatedAtMillis = 5_000L,
            lastError = null,
            diagnosticLogs = listOf("installed 1 handle", "power key hooked"),
        )
        val parsed = HookRuntimeReport.fromJson(report.toJson().toString())
        assertEquals(report, parsed)

        val publishedV4 = PublishedHook(
            id = "local.theta.power",
            version = 4L,
            target = "system",
            file = newHookPayloadName(),
            sha256 = "b".repeat(64),
            signers = "",
            enabled = true,
            publishedBootCount = 10L,
            publishedAtMillis = 6_000L,
            keepRunningOnUpdate = true,
        )
        // Old version v2 still running while v4 published in same boot -> PENDING_RESTART with loaded v2.
        val pendingKept = HookRuntimeResolver.resolve(publishedV4, report, setOf("system"), 10L)
        assertEquals(io.github.bytejuno.thetacore.sdk.HookRuntimeState.PENDING_RESTART, pendingKept.state)
        assertEquals(2L, pendingKept.loadedVersionCode)
        assertEquals(4L, pendingKept.publishedVersionCode)
        assertTrue(pendingKept.keepRunningOnUpdate)
        assertTrue(pendingKept.requiresReboot)

        // Matching version v4 running -> ACTIVE.
        val reportV4 = report.copy(loadedVersion = 4L)
        val active = HookRuntimeResolver.resolve(publishedV4, reportV4, setOf("system"), 10L)
        assertEquals(io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE, active.state)

        // Missing scope overrides active report.
        val scopeMissing = HookRuntimeResolver.resolve(publishedV4, reportV4, setOf("com.android.systemui"), 10L)
        assertEquals(io.github.bytejuno.thetacore.sdk.HookRuntimeState.SCOPE_MISSING, scopeMissing.state)
        assertEquals(false, scopeMissing.scopeGranted)

        // Quarantined report for published version -> QUARANTINED.
        val quarantined = HookRuntimeResolver.resolve(
            publishedV4,
            reportV4.copy(state = io.github.bytejuno.thetacore.sdk.HookRuntimeState.QUARANTINED, lastError = "repeated crashes"),
            setOf("system"),
            10L,
        )
        assertEquals(io.github.bytejuno.thetacore.sdk.HookRuntimeState.QUARANTINED, quarantined.state)
        assertEquals("repeated crashes", quarantined.lastError)

        // Disabled hook -> DISABLED.
        val disabled = HookRuntimeResolver.resolve(publishedV4.copy(enabled = false), reportV4, setOf("system"), 10L)
        assertEquals(io.github.bytejuno.thetacore.sdk.HookRuntimeState.DISABLED, disabled.state)
    }

    @Test fun safeHookRuntimeFileNameHasNoTraversalOrSpecialChars() {
        val fileName = safeHookRuntimeFileName("com.vendor.app:remote")
        assertTrue(fileName.matches(Regex("runtime-[0-9a-f]{64}\\.json")))
    }

    @Test fun selectSystemSlotsToLoadDeduplicatesAliasesByIdAndKeepsDistinctIds() {
        val legacyAndroid = PublishedHook(
            id = "local.theta.power",
            version = 2L,
            target = "android",
            file = newHookPayloadName(),
            sha256 = "a".repeat(64),
            signers = "",
            enabled = true,
            publishedAtMillis = 1_000L,
        )
        val canonicalSystem = legacyAndroid.copy(
            version = 4L,
            target = "system",
            publishedAtMillis = 2_000L,
        )
        val otherSystemHook = PublishedHook(
            id = "local.theta.other",
            version = 1L,
            target = "system_server",
            file = newHookPayloadName(),
            sha256 = "c".repeat(64),
            signers = "",
            enabled = true,
            publishedAtMillis = 1_500L,
        )
        val selected = selectSystemSlotsToLoad(
            listOf(
                "android" to legacyAndroid,
                "system" to canonicalSystem,
                "system_server" to otherSystemHook,
            ),
        )
        assertEquals(2, selected.size)
        assertTrue(selected.any { it.first == "system" && it.second.id == "local.theta.power" && it.second.version == 4L })
        assertTrue(selected.any { it.first == "system_server" && it.second.id == "local.theta.other" })
    }

    @Test fun multiTargetDescriptorReadsAndRejectsInvalidTargets() {
        fun archive(json: String): ByteArray = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("assets/theta-hook.json"))
                zip.write(json.toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()

        val single = HookDescriptor.read(hookArchive("test.single", 1L, "com.example.app"))
        assertEquals(listOf("com.example.app"), single.targets)
        assertEquals("com.example.app", single.displayTargets)
        assertEquals(listOf("com.example.app"), single.canonicalScopes)

        val multi = HookDescriptor.read(
            archive(
                """{"schema":1,"id":"test.multi","version":3,"target":"system","targets":["system","com.heytap.speechassist"],"entry":"sample.Entry"}""",
            ),
        )
        assertEquals("system", multi.target)
        assertEquals(listOf("system", "com.heytap.speechassist"), multi.targets)
        assertEquals("system, com.heytap.speechassist", multi.displayTargets)
        assertEquals(listOf("system", "com.heytap.speechassist"), multi.canonicalScopes)

        assertThrows(IllegalArgumentException::class.java) {
            HookDescriptor.read(
                archive(
                    """{"schema":1,"id":"test.dup","version":1,"target":"system","targets":["system","system"],"entry":"sample.Entry"}""",
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            HookDescriptor.read(
                archive(
                    """{"schema":1,"id":"test.missing","version":1,"target":"system","targets":["com.heytap.speechassist"],"entry":"sample.Entry"}""",
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            HookDescriptor.read(
                archive(
                    """{"schema":1,"id":"test.empty","version":1,"target":"system","targets":[],"entry":"sample.Entry"}""",
                ),
            )
        }

        val prefs = app.getSharedPreferences("hook-multi-slot-same-id-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val sharedFile = newHookPayloadName()
        val sha = "c".repeat(64)
        assertTrue(HookSlotPreferences.writePublication(prefs, multi, sharedFile, sha, 512, "sig", slotTarget = "system"))
        assertTrue(HookSlotPreferences.writePublication(prefs, multi, sharedFile, sha, 512, "sig", slotTarget = "com.heytap.speechassist"))
        val published = readPublishedHooksFromPrefs(prefs)
        assertEquals(2, published.size)
        assertEquals(setOf("system", "com.heytap.speechassist"), published.map { it.target }.toSet())
        assertEquals(setOf(sharedFile), readSelectedRemoteFiles(prefs))

        // Disable both slots by ID via HookHost local fallback.
        HookHost.recordLocalPublishedHookForTest(app, multi, sharedFile, sha, "sig")
        HookHost.disableById(app, multi.id)
        assertFalse(HookHost.statusForId(multi.id)?.enabled ?: true)
    }

    @Test fun hookStatusToolReturnsStructuredReadOnlyPayload() = kotlinx.coroutines.runBlocking {
        val tool = HookStatusTool(app)
        assertEquals("hook_status", tool.id)
        assertEquals(io.github.bytejuno.thetacore.sdk.ToolRisk.READ, tool.spec.risk)
        val args = kotlinx.serialization.json.buildJsonObject {
            put("refresh", kotlinx.serialization.json.JsonPrimitive(false))
        }
        val env = io.github.bytejuno.thetacore.sdk.ToolEnv("r", "s", "c", false, { _, _ -> })
        val result = tool.call(args, env)
        assertFalse(result.isError)
        assertEquals(io.github.bytejuno.thetacore.sdk.ToolEffect.NONE, result.effect)
        val obj = result.structured as kotlinx.serialization.json.JsonObject
        assertTrue("hooks" in obj)
        assertTrue("connected" in obj)
    }

    @Suppress("unused")
    private class SampleReflectTarget(val label: String) {
        constructor() : this("default")
        fun ping(): String = label
        fun ping(suffix: String): String = "$label:$suffix"
    }

    @Test fun reflectionHelpersResolveAllOverloadsConstructorsAndActionIntents() {
        val loader = SampleReflectTarget::class.java.classLoader!!
        val name = SampleReflectTarget::class.java.name
        val overloads = resolveAllHookMethods(loader, name, "ping")
        assertEquals(2, overloads.size)
        val noArgCtor = resolveHookConstructor(loader, name, emptyList())
        assertEquals(0, noArgCtor.parameterCount)
        val strCtor = resolveHookConstructor(loader, name, listOf("java.lang.String"))
        assertEquals(1, strCtor.parameterCount)

        val launched = mutableListOf<Intent>()
        val recorder = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                launched += intent
            }
        }
        assertTrue(
            startThetaIntentFromContext(
                context = recorder,
                action = Intent.ACTION_ASSIST,
                extras = mapOf("source" to "coloros_direct"),
            ),
        )
        val sent = launched.single()
        assertEquals(Intent.ACTION_ASSIST, sent.action)
        assertEquals(THETA_PACKAGE_NAME, sent.`package`)
        assertEquals("coloros_direct", sent.getStringExtra("source"))
        assertFalse(startThetaIntentFromContext("not-a-context", Intent.ACTION_ASSIST))
    }

    @Test fun hookRuntimeFilePathResolvesSystemAppSubprocessAndRejectsUnsafeTargets() {
        assertEquals(
            "$HOOK_RUNTIME_DIR_SYSTEM/${safeHookRuntimeFileName("system")}",
            hookRuntimeFilePath("system"),
        )
        assertEquals(
            "$HOOK_RUNTIME_DIR_SYSTEM/${safeHookRuntimeFileName("android")}",
            hookRuntimeFilePath("android", userId = 10),
        )
        assertEquals(
            "/data/user_de/0/com.android.systemui/files/$HOOK_GROUP/${safeHookRuntimeFileName("com.android.systemui")}",
            hookRuntimeFilePath("com.android.systemui"),
        )
        assertEquals(
            "/data/user_de/10/com.vendor.app/files/$HOOK_GROUP/${safeHookRuntimeFileName("com.vendor.app:remote")}",
            hookRuntimeFilePath("com.vendor.app:remote", userId = 10),
        )
        assertNull(hookRuntimeFilePath("../etc/passwd"))
        assertNull(hookRuntimeFilePath("com.example/evil"))
        assertNull(hookRuntimeFilePath("com.android.systemui", userId = -1))
    }

    @Test fun rootRuntimeBatchScriptAndParserRoundTripMultipleTargets() {
        val sysPath = hookRuntimeFilePath("system")!!
        val sysUiPath = hookRuntimeFilePath("com.android.systemui")!!
        val script = buildRootRuntimeReportBatchScript(
            listOf(
                0 to sysPath,
                1 to sysUiPath,
            ),
        )
        assertTrue(script.contains("read_one 0 '$sysPath'"))
        assertTrue(script.contains("read_one 1 '$sysUiPath'"))

        val sysJson = HookRuntimeReport(
            id = "io.github.bytejuno.theta.plugin.coloros",
            target = "system",
            loadedVersion = 7L,
            state = io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE,
            bootCount = 283L,
            updatedAtMillis = 1_000L,
        ).toJson().toString()
        val sysUiJson = HookRuntimeReport(
            id = "io.github.bytejuno.theta.plugin.coloros",
            target = "com.android.systemui",
            loadedVersion = 7L,
            state = io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE,
            pid = 6102,
            bootCount = 283L,
            updatedAtMillis = 2_000L,
            diagnosticLogs = listOf("SystemUiNavAssistHook installed=4"),
        ).toJson().toString()

        val rawOutput = """
            $HOOK_RUNTIME_BATCH_BEGIN_PREFIX${0}$HOOK_RUNTIME_BATCH_MARKER_SUFFIX
            $sysJson
            $HOOK_RUNTIME_BATCH_END_PREFIX${0}$HOOK_RUNTIME_BATCH_MARKER_SUFFIX
            $HOOK_RUNTIME_BATCH_BEGIN_PREFIX${1}$HOOK_RUNTIME_BATCH_MARKER_SUFFIX
            $sysUiJson
            $HOOK_RUNTIME_BATCH_END_PREFIX${1}$HOOK_RUNTIME_BATCH_MARKER_SUFFIX
        """.trimIndent()

        val parsed = parseRootRuntimeReportBatch(
            output = rawOutput,
            indexToTarget = mapOf(
                0 to "system",
                1 to "com.android.systemui",
                2 to "com.heytap.speechassist",
            ),
        )
        assertEquals(setOf("system", "com.android.systemui"), parsed.keys)
        assertEquals(sysJson, parsed["system"])
        assertEquals(sysUiJson, parsed["com.android.systemui"])
        assertNull(parsed["com.heytap.speechassist"])
    }

    @Test fun runtimeStorePersistsAndHydratesNewestReportAcrossProcessRestarts() {
        val prefs = app.getSharedPreferences("hook-runtime-cache-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val older = HookRuntimeReport(
            id = "io.github.bytejuno.theta.plugin.coloros",
            target = "com.android.systemui",
            loadedVersion = 7L,
            state = io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE,
            pid = 6102,
            bootCount = 283L,
            updatedAtMillis = 1_000L,
            diagnosticLogs = listOf("initial"),
        )
        val newer = older.copy(updatedAtMillis = 2_000L, diagnosticLogs = listOf("initial", "updated"))

        val firstStore = HookRuntimeStore()
        firstStore.record(newer, prefs)
        // Stale older report must not overwrite newer persisted report.
        firstStore.record(older, prefs)
        assertEquals(newer, firstStore.get("com.android.systemui"))

        // Simulate Theta process cold start with a fresh in-memory store.
        val coldStartedStore = HookRuntimeStore()
        coldStartedStore.hydrateFrom(prefs)
        assertEquals(newer, coldStartedStore.get("com.android.systemui"))

        coldStartedStore.clearTarget("com.android.systemui", prefs)
        assertNull(coldStartedStore.get("com.android.systemui"))
        val afterClearStore = HookRuntimeStore()
        afterClearStore.hydrateFrom(prefs)
        assertNull(afterClearStore.get("com.android.systemui"))
    }

    @Test fun refreshRuntimeStatusReadsNonSystemTargetsAndRestoresFromCache() {
        val prevBoot = android.provider.Settings.Global.getInt(
            app.contentResolver,
            android.provider.Settings.Global.BOOT_COUNT,
            -1,
        )
        try {
            android.provider.Settings.Global.putInt(
                app.contentResolver,
                android.provider.Settings.Global.BOOT_COUNT,
                283,
            )
            HookHost.resetRuntimeStoreForTest(app, clearPersisted = true)

            val descriptor = HookDescriptor(
                id = "io.github.bytejuno.theta.plugin.coloros",
                version = 7L,
                target = "system",
                entry = "coloros.Suite",
                targets = listOf("system", "com.android.systemui", "com.heytap.speechassist"),
            )
            val localPrefs = app.getSharedPreferences("theta-hook-registry", Context.MODE_PRIVATE)
            localPrefs.edit().clear().commit()
            val file = newHookPayloadName()
            val sha = "d".repeat(64)
            for (target in descriptor.targets) {
                assertTrue(
                    HookSlotPreferences.writePublication(
                        preferences = localPrefs,
                        descriptor = descriptor,
                        fileName = file,
                        sha256 = sha,
                        size = 128,
                        signers = "sig",
                        slotTarget = target,
                    ),
                )
            }

            val sysReport = HookRuntimeReport(
                id = descriptor.id,
                target = "system",
                loadedVersion = 7L,
                state = io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE,
                pid = 4667,
                bootCount = 283L,
                updatedAtMillis = 10_000L,
            )
            val sysUiReport = HookRuntimeReport(
                id = descriptor.id,
                target = "com.android.systemui",
                loadedVersion = 7L,
                state = io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE,
                pid = 6102,
                bootCount = 283L,
                updatedAtMillis = 11_000L,
                diagnosticLogs = listOf("SystemUiNavAssistHook installed=4"),
            )
            val staleBreenoReport = HookRuntimeReport(
                id = descriptor.id,
                target = "com.heytap.speechassist",
                loadedVersion = 5L,
                state = io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE,
                pid = 11930,
                bootCount = 282L,
                updatedAtMillis = 5_000L,
            )
            val statuses = HookHost.refreshRuntimeStatusBlocking(app) { target ->
                when (target) {
                    "system" -> sysReport.toJson().toString()
                    "com.android.systemui" -> sysUiReport.toJson().toString()
                    "com.heytap.speechassist" -> staleBreenoReport.toJson().toString()
                    else -> null
                }
            }.associateBy { it.target }

            assertEquals(io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE, statuses["system"]?.state)
            assertEquals(7L, statuses["system"]?.loadedVersionCode)
            assertEquals(io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE, statuses["com.android.systemui"]?.state)
            assertEquals(7L, statuses["com.android.systemui"]?.loadedVersionCode)
            assertEquals(6102, statuses["com.android.systemui"]?.pid)
            // Previous boot report must remain UNKNOWN in current boot.
            assertEquals(io.github.bytejuno.thetacore.sdk.HookRuntimeState.UNKNOWN, statuses["com.heytap.speechassist"]?.state)
            assertNull(statuses["com.heytap.speechassist"]?.loadedVersionCode)

            // Clear in-memory store only (simulating Theta process restart) and verify loadRegistry restores cache.
            HookHost.resetRuntimeStoreForTest(app, clearPersisted = false)
            HookHost.loadRegistry(app)
            val restored = HookHost.hookStatuses.value.associateBy { it.target }
            assertEquals(io.github.bytejuno.thetacore.sdk.HookRuntimeState.ACTIVE, restored["com.android.systemui"]?.state)
            assertEquals(7L, restored["com.android.systemui"]?.loadedVersionCode)
        } finally {
            HookHost.resetRuntimeStoreForTest(app, clearPersisted = true)
            app.getSharedPreferences("theta-hook-registry", Context.MODE_PRIVATE).edit().clear().commit()
            if (prevBoot >= 0) {
                android.provider.Settings.Global.putInt(
                    app.contentResolver,
                    android.provider.Settings.Global.BOOT_COUNT,
                    prevBoot,
                )
            }
        }
    }
}
