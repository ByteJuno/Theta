package io.github.bytejuno.thetacore.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HookPluginSdkTest {
    @Test fun legacyApiLevel1HookEnvironmentRemainsSourceAndBinaryCompatible() {
        val recorded = mutableListOf<String>()
        val legacyEnv = object : HookEnvironment {
            override fun afterString(className: String, methodName: String, callback: HookStringCallback) {
                recorded += "$className#$methodName:${callback.transform("ok")}"
            }
        }
        val plugin = object : HookPlugin {
            override fun install(environment: HookEnvironment) {
                environment.afterString("sample.Target", "value") { "wrapped($it)" }
            }
        }
        plugin.install(legacyEnv)
        assertEquals(listOf("sample.Target#value:wrapped(ok)"), recorded)
        assertThrows(UnsupportedOperationException::class.java) {
            legacyEnv.beforeMethod("sample.Target", "run") { }
        }
        assertThrows(UnsupportedOperationException::class.java) {
            legacyEnv.afterMethod("sample.Target", "run", listOf("java.lang.String")) { }
        }
        assertFalse(legacyEnv.launchThetaWakeup(Any()))
        assertFalse(legacyEnv.launchThetaWakeup(Any(), initialText = "hi", autoSend = true))
        legacyEnv.logDiagnostic("sample diagnostic line")
    }

    @Test fun hookSdkPublicSignaturesNeverExposeLibxposedTypes() {
        val types = listOf(
            HookPlugin::class.java,
            HookEnvironment::class.java,
            HookCall::class.java,
            HookMethodCallback::class.java,
            HookStringCallback::class.java,
        )
        for (type in types) {
            for (method in type.methods) {
                assertFalse(
                    "Return type of ${type.simpleName}.${method.name} leaks libxposed",
                    method.returnType.name.contains("libxposed", ignoreCase = true) ||
                        method.returnType.name.contains("xposed", ignoreCase = true),
                )
                for (param in method.parameterTypes) {
                    assertFalse(
                        "Parameter type of ${type.simpleName}.${method.name} leaks libxposed",
                        param.name.contains("libxposed", ignoreCase = true) ||
                            param.name.contains("xposed", ignoreCase = true),
                    )
                }
            }
        }
    }

    @Test fun hookCallSupportsArgsMutationResultAndReturnEarly() {
        var returnedEarly = false
        var earlyValue: Any? = null
        val call = object : HookCall {
            override val thisObject: Any = "receiver"
            override val args: Array<Any?> = arrayOf("first", 1)
            override var result: Any? = "original"
            override fun returnEarly(value: Any?) {
                returnedEarly = true
                earlyValue = value
                result = value
            }
        }
        val callback = HookMethodCallback { frame ->
            frame.args[0] = "updated"
            frame.returnEarly("short-circuited")
        }
        callback.handle(call)
        assertEquals("receiver", call.thisObject)
        assertEquals("updated", call.args[0])
        assertTrue(returnedEarly)
        assertEquals("short-circuited", earlyValue)
        assertEquals("short-circuited", call.result)
    }
}
