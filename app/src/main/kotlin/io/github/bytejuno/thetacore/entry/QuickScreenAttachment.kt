package io.github.bytejuno.thetacore.entry

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.MediaContentReader
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import io.github.bytejuno.thetacore.screen.ScreenModelMedia
import java.util.UUID
import kotlinx.coroutines.*

/** A user click admits one READ through the existing durable gate and exclusive screen lease.
 * This path cannot run models, input gestures or UI-tree tools, nor approve recovery barriers. */
internal suspend fun captureQuickAttachment(service: HostToolExecutionService, sessionId: String,
    validate: (ByteArray) -> ValidatedUserImage = ::validateAndDecodeAndroidUserImage): PendingUserImage =
    withContext(Dispatchers.IO) {
        val run = "quick-screen-${UUID.randomUUID()}"
        val call = UUID.randomUUID().toString()
        try {
            val definition = service.catalog.freezeSubset(run, setOf(QuickEntryContract.CAPTURE_TOOL))
                .values.singleOrNull { it.toolKey == QuickEntryContract.CAPTURE_TOOL }
                ?: error("Screenshot tool unavailable")
            val input = InvocationInput(BindingValue(QuickEntryContract.CAPTURE_PROVIDER, run, null, 0, null, call),
                run, sessionId, run, run, 0, "{}", definition, false, definition.initialRisk)
            ensureActive()
            // The first ledger write also saves a transient editor for crash recovery.
            service.prepare(input)
            // Clicking the accurately labelled chip is consent for this one screen READ only.
            service.ledger.get(call)?.pending?.let { service.decide(call, it.id, Decision.ALLOW_ONCE) }
            service.dispatch(call)
            // Logical timeout/cancellation restores the UI while the service keeps observing
            // the worker and owns its resource lease until actual exit. Success still waits.
            service.runBridge().awaitTerminal(call)
            val record = requireNotNull(service.ledger.get(call))
            check(record.state == Status.SUCCEEDED)
            val blob = requireNotNull(record.result?.output?.media?.singleOrNull())
            val bytes = requireNotNull(ScreenModelMedia(service.ledger, sessionId, MediaContentReader { null }).reader.read(
                io.github.bytejuno.thetacore.agent.protocol.blobRef(blob.id, blob.mimeType, blob.sizeBytes)))
            val image = validate(bytes)
            PendingUserImage(mimeType = image.mimeType, bytes = image.bytes)
        } finally {
            // Cancellation requests retirement, never early lease release or fabricated exit.
            withContext(NonCancellable) { service.cancel(call); service.finishChatRun(run) }
        }
    }
