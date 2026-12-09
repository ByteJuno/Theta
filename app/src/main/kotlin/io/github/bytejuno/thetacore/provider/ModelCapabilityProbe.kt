package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiRunSnapshot
import io.github.bytejuno.thetacore.agent.transport.ModelTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.util.Base64

enum class ProbeStatus { PASS, FAIL, SKIPPED }

data class ModelProbeResult(
    val text: ProbeStatus,
    val tools: ProbeStatus,
    val vision: ProbeStatus,
    val latencyMs: Long,
    val errorMessage: String? = null,
)

/** Explicit, bounded generation only: no history, settings writes, retries or tool execution. */
internal object ModelCapabilityProbe {
    // Valid 67-byte, 1x1 grayscale PNG. Return a copy so readers cannot mutate subsequent probes.
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAAAAAA6fptVAAAACklEQVR4nGNgAAAAAgABSK+kcQAAAABJRU5ErkJggg==",
    )
    private enum class Step { TEXT, TOOLS, VISION }
    private data class Outcome(val status: ProbeStatus, val error: String? = null)

    suspend fun probe(snapshot: OpenAiRunSnapshot, transportFactory: (() -> ModelTransport)? = null): ModelProbeResult {
        val start = System.nanoTime()
        val text = attempt(snapshot, transportFactory, Step.TEXT)
        val latency = (System.nanoTime() - start) / 1_000_000
        if (text.status == ProbeStatus.FAIL) return ModelProbeResult(
            ProbeStatus.FAIL, ProbeStatus.SKIPPED, ProbeStatus.SKIPPED, latency, text.error,
        )
        val tools = attempt(snapshot, transportFactory, Step.TOOLS)
        val vision = if (snapshot.protocol == "openai-chat" && !snapshot.settings.compat.supportsImageInput)
            Outcome(ProbeStatus.SKIPPED) else attempt(snapshot, transportFactory, Step.VISION)
        return ModelProbeResult(text.status, tools.status, vision.status, latency, tools.error ?: vision.error)
    }

    private suspend fun attempt(snapshot: OpenAiRunSnapshot, factory: (() -> ModelTransport)?, step: Step): Outcome = try {
        withTimeout(20_000) {
            val reader = MediaContentReader { blob -> if (blob.id == "capability-probe") png.copyOf() else null }
            val target = if (factory == null) snapshot.target(mediaReader = reader) else snapshot.target(factory(), reader)
            // Deliberately independent of saved output limits, stop sequences and system prompts.
            val request = chatRequest(snapshot.settings.model) {
                maxOutputTokens = 32
                extraBody = snapshot.settings.extraBody
                messages = listOf(when (step) {
                    Step.TEXT -> message(Role.USER, textPart("Reply with OK."))
                    Step.TOOLS -> message(Role.USER, textPart("Call probe_ping with an empty object."))
                    Step.VISION -> message(Role.USER, textPart("Look at this image and reply with OK."),
                        mediaPart(MediaKind.IMAGE, blobRef("capability-probe", "image/png", png.size.toLong())))
                })
                if (step == Step.TOOLS) {
                    tools = listOf(modelTool("probe_ping", "Check tool calling.", Json.parseToJsonElement(
                        """{"type":"object","properties":{},"additionalProperties":false}""").jsonObject))
                    toolChoice = namedTool("probe_ping")
                }
            }
            var hasText = false
            var finished = false
            var failed = false
            val toolParts = mutableSetOf<Int>()
            var completeTool = false
            target.provider.chat(request, target.credentials).collect { event ->
                currentCoroutineContext().ensureActive()
                when (event) {
                    is ModelEvent.TextDelta -> if (event.text.isNotBlank()) hasText = true
                    is ModelEvent.ToolCallStart -> if (event.name == "probe_ping") toolParts.add(event.index)
                    is ModelEvent.PartEnd -> if (event.index in toolParts && event.complete) completeTool = true
                    is ModelEvent.Finished -> finished = true
                    is ModelEvent.Failed -> failed = true
                    else -> Unit
                }
            }
            currentCoroutineContext().ensureActive()
            val passed = !failed && finished && when (step) {
                Step.TEXT -> hasText
                Step.TOOLS -> completeTool
                Step.VISION -> true
            }
            if (passed) Outcome(ProbeStatus.PASS) else Outcome(ProbeStatus.FAIL, "PROBE_${step.name}_FAILED")
        }
    } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        Outcome(ProbeStatus.FAIL, "PROBE_TIMEOUT")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Never relay exceptions, response bodies, model text, endpoint URLs or credentials.
        Outcome(ProbeStatus.FAIL, "PROBE_${step.name}_FAILED")
    }
}
