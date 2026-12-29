package io.github.bytejuno.thetacore.plugin.tools

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.provider.openai.ApiKeyCredentials
import io.github.bytejuno.thetacore.agent.provider.openai.ImageGenerationOptions
import io.github.bytejuno.thetacore.agent.provider.openai.ImageLimits
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiProviderSettings
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.chat.IMAGE_COMPLETE
import io.github.bytejuno.thetacore.chat.IMAGE_FAILED
import io.github.bytejuno.thetacore.chat.ImageAttachments
import io.github.bytejuno.thetacore.plugin.AndroidAgentStore
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class HostImageGenerationToolTest {
    @get:Rule val temp = TemporaryFolder()
    private val owners = mutableListOf<AndroidAgentStore>()

    private fun openStore(): ImageAttachments {
        val owner = AndroidAgentStore.open(temp.newFolder(), BundledSQLiteDriver()) {}
        owners += owner
        return ImageAttachments(owner.privateImages)
    }

    @After fun closeOwners() {
        owners.forEach { it.close() }
    }

    private fun snapshot() = OpenAiRunSnapshot(
        OpenAiProviderSettings("images", "https://example.invalid/v1", "gemini-2.5-flash-image"),
        ApiKeyCredentials("private-test-key"),
        protocol = "gemini",
    )

    private fun env(session: String = "session", call: String = "call") =
        ToolEnv("run", session, call, false, { _, _ -> })

    @Test fun mergesExplicitArgsOverDefaultsAndFallsBackWhenOmitted() = runBlocking {
        val store = openStore()
        val captured = mutableListOf<ImageGenerationOptions>()
        val tool = HostImageGenerationTool(
            attachments = store,
            generate = { _, _ -> throw AssertionError("Should use generateWithOptions") },
            normalize = { it },
            generateWithOptions = { _, _, options ->
                captured += options
                byteArrayOf(9, 8, 7)
            },
            defaultOptions = { ImageGenerationOptions(aspectRatio = "16:9", resolution = "2K") },
        )
        tool.configurations.bind("run", snapshot().withImageSnapshot(snapshot()))

        val defaultResult = tool.call(buildJsonObject { put("prompt", "mountain sunrise") }, env(call = "call-1"))
        assertEquals(IMAGE_COMPLETE, defaultResult.text)
        assertEquals(ToolEffect.APPLIED, defaultResult.effect)
        assertEquals("16:9", captured[0].aspectRatio)
        assertEquals("2K", captured[0].resolution)
        assertTrue(captured[0].referenceImages.isEmpty())

        val overrideResult = tool.call(
            buildJsonObject {
                put("prompt", "portrait")
                put("aspect_ratio", "9:16")
                put("resolution", "4K")
            },
            env(call = "call-2"),
        )
        assertEquals(IMAGE_COMPLETE, overrideResult.text)
        assertEquals("9:16", captured[1].aspectRatio)
        assertEquals("4K", captured[1].resolution)
    }

    @Test fun resolvesPrivateAndWorkspaceReferenceImagesAndNormalizesThem() = runBlocking {
        val store = openStore()
        val privateBytes = byteArrayOf(1, 2, 3)
        val workspaceBytes = byteArrayOf(4, 5, 6)
        assertTrue(store.claim("session", "prev-call"))
        store.save("session", "prev-call", privateBytes)

        var captured: ImageGenerationOptions? = null
        val tool = HostImageGenerationTool(
            attachments = store,
            generate = { _, _ -> throw AssertionError("Should use generateWithOptions") },
            normalize = { input -> byteArrayOf(0) + input },
            generateWithOptions = { _, _, options ->
                captured = options
                byteArrayOf(7, 8, 9)
            },
            readReference = { toolEnv, ref ->
                when {
                    ref.startsWith("private:") -> store.read(toolEnv.sessionId, ref.removePrefix("private:"))
                    ref == "assets/sketch.png" -> workspaceBytes
                    else -> null
                }
            },
        )
        tool.configurations.bind("run", snapshot().withImageSnapshot(snapshot()))

        val result = tool.call(
            buildJsonObject {
                put("prompt", "combine both")
                putJsonArray("reference_images") {
                    add("private:prev-call")
                    add("assets/sketch.png")
                }
            },
            env(call = "edit-call"),
        )
        assertEquals(IMAGE_COMPLETE, result.text)
        val refs = captured!!.referenceImages
        assertEquals(2, refs.size)
        assertArrayEquals(byteArrayOf(0, 1, 2, 3), refs[0])
        assertArrayEquals(byteArrayOf(0, 4, 5, 6), refs[1])
        assertArrayEquals(byteArrayOf(0, 7, 8, 9), store.read("session", "edit-call"))
    }

    @Test fun missingReferenceOrExcessReferencesFailWithoutClaimingAttempt() = runBlocking {
        val store = openStore()
        val calls = AtomicInteger()
        val tool = HostImageGenerationTool(
            attachments = store,
            generate = { _, _ -> calls.incrementAndGet(); byteArrayOf(1) },
            normalize = { it },
            generateWithOptions = { _, _, _ -> calls.incrementAndGet(); byteArrayOf(1) },
            readReference = { _, _ -> null },
        )
        tool.configurations.bind("run", snapshot().withImageSnapshot(snapshot()))

        val missing = tool.call(
            buildJsonObject {
                put("prompt", "edit missing")
                putJsonArray("reference_images") { add("private:does-not-exist") }
            },
            env(call = "missing-ref"),
        )
        assertEquals(IMAGE_FAILED, missing.text)
        assertTrue(missing.isError)
        assertEquals(ToolEffect.NONE, missing.effect)
        assertFalse(store.hasAttempt("session", "missing-ref"))
        assertEquals(0, calls.get())

        val tooMany = tool.call(
            buildJsonObject {
                put("prompt", "too many refs")
                putJsonArray("reference_images") {
                    repeat(ImageLimits.PER_MESSAGE + 1) { add("img-$it.png") }
                }
            },
            env(call = "too-many"),
        )
        assertEquals(IMAGE_FAILED, tooMany.text)
        assertEquals(ToolEffect.NONE, tooMany.effect)
        assertFalse(store.hasAttempt("session", "too-many"))
        assertEquals(0, calls.get())
    }

    @Test fun unsupportedEditsAndSizesDoNotReadReferencesOrClaimAttempts() = runBlocking {
        val store = openStore()
        val tool = HostImageGenerationTool(store,
            generate = { _, _ -> throw AssertionError("must not submit") },
            readReference = { _, _ -> throw AssertionError("must not read") })
        val kolors = OpenAiRunSnapshot(OpenAiProviderSettings("kolors", "https://api.siliconflow.cn/v1",
            "Kwai-Kolors/Kolors"), ApiKeyCredentials("test-key"))
        tool.configurations.bind("run", snapshot().withImageSnapshot(kolors))
        val invalid = listOf(
            buildJsonObject { put("prompt", "draw"); put("resolution", "4K") },
            buildJsonObject { put("prompt", "edit"); putJsonArray("reference_images") { add("private:ref") } },
        )
        invalid.forEach {
            val result = tool.call(it, env())
            assertTrue(result.isError)
            assertEquals(ToolEffect.NONE, result.effect)
            assertFalse(store.hasAttempt("session", "call"))
        }
    }

    @Test fun promptOnlyLegacyGeneratorStillWorksWhenGenerateWithOptionsIsNull() = runBlocking {
        val store = openStore()
        val legacyOutput = byteArrayOf(42, 43)
        var capturedPrompt: String? = null
        val tool = HostImageGenerationTool(
            attachments = store,
            generate = { _, prompt ->
                capturedPrompt = prompt
                legacyOutput
            },
            normalize = { it },
        )
        tool.configurations.bind("run", snapshot().withImageSnapshot(snapshot()))

        val result = tool.call(buildJsonObject { put("prompt", "simple sketch") }, env(call = "legacy"))
        assertEquals(IMAGE_COMPLETE, result.text)
        assertEquals("simple sketch", capturedPrompt)
        assertArrayEquals(legacyOutput, store.read("session", "legacy"))
    }
}
