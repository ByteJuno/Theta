package io.github.bytejuno.thetacore.plugin

import android.content.ActivityNotFoundException
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.callBinding
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.utility.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class UtilityToolsTest {
    private class Backend : UtilityBackend {
        var clip: String? = null
        var clipLabel: String? = null
        var opened = mutableListOf<String>()
        var launchFailure: RuntimeException? = null
        override fun readText() = clip
        override fun writeText(text: String, label: String?) { clip = text; clipLabel = label }
        override fun openUrl(url: String) { launchFailure?.let { throw it }; opened.add(url) }
    }

    private val backend = Backend()
    private val tools = utilityTools(backend, Int::toString).associateBy { it.id }
    private val env = ToolEnv("run", "session", "call", false, { _, _ -> })
    private suspend fun call(id: String, vararg args: Pair<String, String>) =
        tools.getValue(id).call(buildJsonObject { args.forEach { (key, value) -> put(key, value) } }, env)

    @Test fun clipboardReturnsOnlyTextAndHandlesEmpty() = runBlocking {
        for (empty in listOf(null, "")) {
            backend.clip = empty
            assertEquals(R.string.utility_clipboard_empty.toString(), call("clipboard_read").text)
        }
        backend.clip = " hello\n世界 "
        val result = call("clipboard_read")
        assertEquals(backend.clip, result.text)
        assertEquals(ToolEffect.NONE, result.effect)
    }

    @Test fun clipboardWriteValidatesUtf8AndLabelBeforeWriting() = runBlocking {
        val text = "😀".repeat(16384)
        val label = "é".repeat(128)
        assertEquals(ToolEffect.APPLIED, call("clipboard_write", "text" to text, "label" to label).effect)
        for (bad in listOf(text + "x", "a\u0000b", "\uD800", "\uDC00")) {
            assertTrue(call("clipboard_write", "text" to bad).isError)
        }
        for (bad in listOf(label + "x", "x\u0000", "\uD800")) {
            assertTrue(call("clipboard_write", "text" to "new", "label" to bad).isError)
        }
        assertTrue(call("clipboard_write").isError)
        assertEquals(text, backend.clip)
        assertEquals(label, backend.clipLabel)
        assertFalse(call("clipboard_write", "text" to "").isError)
        assertEquals("", backend.clip)
        assertNull(backend.clipLabel)
    }

    @Test fun onlyAbsoluteWebLinksReachLauncher() = runBlocking {
        for (bad in listOf("file:///tmp/file", "content://media/foo", "intent://example", "javascript:alert(1)",
            "tel:123", "data:text/plain,hi", "//example.org", "https:example.org", "https://",
            "https://x\\@example.org", " https://example.org", "https://u:p@example.org")) {
            assertEquals(ToolEffect.NONE, call("device_open_url", "url" to bad).also { assertTrue(it.isError) }.effect)
        }
        val allowed = listOf("http://example.org", "HTTPS://example.org/a?q=1#fragment")
        for (url in allowed) assertEquals(ToolEffect.APPLIED, call("device_open_url", "url" to url).effect)
        assertEquals(allowed, backend.opened)
        for ((error, message) in listOf(ActivityNotFoundException() to R.string.utility_url_missing,
            SecurityException() to R.string.utility_url_denied)) {
            backend.launchFailure = error
            val failed = call("device_open_url", "url" to allowed.first())
            assertTrue(failed.isError)
            assertEquals(message.toString(), failed.text)
            assertEquals(ToolEffect.NONE, failed.effect)
        }
    }

    @Test fun hostRegistersRisksAndArchivesLargeClipboardInOwningSession() = runBlocking {
        val dir = Files.createTempDirectory("utility-tools").toFile()
        val budget = PluginExecutionBudget()
        try {
            openTestStore(dir).use { store ->
                val service = HostToolBridgeRoot(budget).initialize(
                    policy = ApprovalPolicy(mode = { ApprovalMode.STRICT }),
                    utilityTools = tools.values.toList(),
                ) { store }
                val catalog = service.catalog.freeze(env.runId).values.associateBy { it.toolKey }
                val read = catalog.getValue("host/clipboard_read")
                assertEquals(Risk.READ, read.declaredRisk)
                assertTrue(read.parallelSafe)
                for ((id, risk) in mapOf("clipboard_write" to Risk.WRITE, "device_open_url" to Risk.DEVICE_CONTROL)) {
                    val definition = catalog.getValue("host/$id")
                    assertEquals(risk, definition.declaredRisk)
                    assertFalse(definition.idempotent)
                    val args = if (id == "clipboard_write") """{"text":"hello"}""" else """{"url":"https://example.org"}"""
                    val input = InvocationInput(BindingValue.copyOf(callBinding("test", id, null, 0, id)),
                        "chain", env.sessionId, env.runId, id, 0, args, definition, false, risk)
                    assertNotNull((service.prepare(input) as Mutation.Applied).record.pending)
                }
                assertNull(backend.clip)
                assertTrue(backend.opened.isEmpty())
                val original = "测试😀".repeat(5000)
                backend.clip = original
                val input = InvocationInput(BindingValue.copyOf(callBinding("test", "read", null, 0, "read")),
                    "chain", env.sessionId, env.runId, "read", 0, "{}", read, false, Risk.READ)
                service.prepare(input)
                service.dispatch(input.binding.callId)
                service.awaitObservedExit(input.binding.callId)
                val result = service.ledger.get(input.binding.callId)!!.result!!
                val ref = result.output!!.raw
                assertTrue(result.text.startsWith("测试"))
                assertTrue(result.text.contains(ref.id))
                assertTrue(result.text.toByteArray().size <= 32 * 1024)
                assertTrue(service.ledger.readSessionBlob("other", ref.id, 0).second.isNotEmpty())
                assertThrows(BlobReadException::class.java) { service.ledger.readSessionBlob("other", "f".repeat(64), 0) }
                val data = ByteArrayOutputStream()
                while (data.size() < ref.sizeBytes) {
                    data.write(service.ledger.readSessionBlob(env.sessionId, ref.id, data.size().toLong()).second)
                }
                assertEquals(original, Json.decodeFromString(RawToolOutput.serializer(), data.toString("UTF-8")).content.single().text)
            }
        } finally { budget.close(); dir.deleteRecursively() }
    }
}
