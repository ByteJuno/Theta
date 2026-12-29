package io.github.bytejuno.thetacore.chat

import android.content.Context
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.agent.ledger.ApprovalPolicy
import io.github.bytejuno.thetacore.agent.ledger.ApprovalRequest
import io.github.bytejuno.thetacore.agent.ledger.InvocationInput
import io.github.bytejuno.thetacore.agent.ledger.Risk
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.Properties
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ChatApprovalSettings(
    val mode: ApprovalMode = ApprovalMode.FULL_AUTO,
    val allowRootLongTerm: Boolean = false,
    val revokedReceipts: Set<String> = emptySet(),
    val deniedTools: Set<String> = emptySet(),
    val askTools: Set<String> = emptySet(),
    val riskOverrides: Map<String, Risk> = emptyMap(),
    val rulesUnavailable: Boolean = false,
)

internal val alwaysConfirmTools = setOf(
    STORY_WRITE,
    io.github.bytejuno.thetacore.calendar.CALENDAR_APPLY,
    io.github.bytejuno.thetacore.appfunctions.APP_FUNCTION_EXECUTE,
    io.github.bytejuno.thetacore.utility.DEVICE_SETTINGS_KEY,
    io.github.bytejuno.thetacore.personal.PERSONAL_SEARCH_KEY,
    io.github.bytejuno.thetacore.personal.ACTIVITY_SUMMARY_KEY,
)

internal fun canGrantMultiCallApproval(
    approval: ApprovalRequest, allowRootLongTerm: Boolean, toolKey: String? = null,
): Boolean = toolKey !in alwaysConfirmTools && approval.unknownCalls.isEmpty() &&
    (approval.risk != Risk.ROOT || allowRootLongTerm)

/**
 * Host-owned local persistence for per-tool rules and grant preferences.
 * Fresh installations default to FULL_AUTO. Unreadable rules block tools until a successful reload.
 */
internal class ChatApprovalSettingsStore(noBackupDirectory: File) {
    private val root = noBackupDirectory.absoluteFile.toPath().normalize()
    private val directory = root.resolve(DIRECTORY)
    private val file = directory.resolve(FILE_NAME)
    private val lock = locks[(file.toString().hashCode() and Int.MAX_VALUE) % locks.size]
    @Volatile private var initialized = false
    private val mutableState = MutableStateFlow(ChatApprovalSettings())
    val state: StateFlow<ChatApprovalSettings> = mutableState.asStateFlow()

    fun ensureLoaded(): ChatApprovalSettings = synchronized(lock) {
        if (!initialized || mutableState.value.rulesUnavailable) {
            mutableState.value = readFromDisk(allowMissing = !initialized)
            initialized = true
        }
        mutableState.value
    }

    fun current(): ChatApprovalSettings = if (initialized) mutableState.value else ensureLoaded()

    fun setAllowRootLongTerm(allowed: Boolean): ChatApprovalSettings = synchronized(lock) {
        val base = ensureLoaded()
        updateLocked(base.copy(allowRootLongTerm = allowed))
    }

    fun revoke(receiptIds: Set<String>): ChatApprovalSettings = synchronized(lock) {
        val base = ensureLoaded()
        updateLocked(base.copy(revokedReceipts = base.revokedReceipts + receiptIds))
    }

    fun setToolRule(toolKey: String, denied: Boolean, risk: Risk?, ask: Boolean? = null): ChatApprovalSettings = synchronized(lock) {
        require(toolKey.contains('/') && toolKey.length <= 4096)
        val base = ensureLoaded()
        val nextAsk = when (ask) {
            true -> base.askTools + toolKey
            false -> base.askTools - toolKey
            null -> base.askTools
        }
        updateLocked(base.copy(
            deniedTools = if (denied) base.deniedTools + toolKey else base.deniedTools - toolKey,
            askTools = nextAsk,
            riskOverrides = if (risk == null) base.riskOverrides - toolKey else base.riskOverrides + (toolKey to risk),
        ))
    }

    fun setToolAsk(toolKey: String, ask: Boolean): ChatApprovalSettings = synchronized(lock) {
        require(toolKey.contains('/') && toolKey.length <= 4096)
        val base = ensureLoaded()
        updateLocked(base.copy(
            askTools = if (ask) base.askTools + toolKey else base.askTools - toolKey,
        ))
    }

    fun policy(denied: (InvocationInput) -> Boolean = { false }): ApprovalPolicy = ApprovalPolicy(
        denied = { input ->
            // A missing deny list cannot be treated as an empty one, even for read-only tools.
            val settings = current()
            settings.rulesUnavailable || input.definition?.toolKey in settings.deniedTools || denied(input)
        },
        allowRootLongTerm = { current().allowRootLongTerm },
        mode = { current().mode },
        grantRevoked = { it.request.id in current().revokedReceipts },
        riskOverride = { current().riskOverrides[it] },
        askTools = { current().askTools + alwaysConfirmTools },
    )

    private fun updateLocked(next: ChatApprovalSettings): ChatApprovalSettings {
        check(!next.rulesUnavailable) { "Approval rules unavailable; restore settings before saving" }
        persist(next)
        mutableState.value = next
        initialized = true
        return next
    }

    private fun readFromDisk(allowMissing: Boolean): ChatApprovalSettings {
        checkDirectories()
        return try {
            if (Files.notExists(file, NOFOLLOW_LINKS)) {
                // A failed read cannot be repaired by dropping the saved deny/revocation rules.
                check(allowMissing) { "Previously unavailable approval rules must be restored" }
                return ChatApprovalSettings(mode = ApprovalMode.FULL_AUTO, allowRootLongTerm = false)
            }
            check(Files.isRegularFile(file, NOFOLLOW_LINKS))
            check(Files.size(file) <= MAX_BYTES)
            val props = Properties()
            Files.newInputStream(file, READ, NOFOLLOW_LINKS).use { input ->
                props.load(input.reader(Charsets.UTF_8))
            }
            // Validate legacy backups but never reactivate a retired global mode.
            ApprovalMode.valueOf(requireNotNull(props.getProperty(KEY_MODE)).trim())
            val allowRoot = when (props.getProperty(KEY_ALLOW_ROOT_LONG_TERM)?.trim()) {
                "true" -> true
                "false", null -> false
                else -> error("Invalid Root approval setting")
            }
            ApprovalToolRulesCodec.decode(props, ChatApprovalSettings(allowRootLongTerm = allowRoot))
        } catch (_: Exception) {
            // Keep the mode for compatibility; rulesUnavailable blocks execution and preference writes.
            ChatApprovalSettings(mode = ApprovalMode.FULL_AUTO, allowRootLongTerm = false, rulesUnavailable = true)
        }
    }

    private fun checkDirectories() {
        for (parent in listOf(root, directory)) {
            check(Files.notExists(parent, NOFOLLOW_LINKS) || Files.isDirectory(parent, NOFOLLOW_LINKS))
        }
    }

    private fun persist(settings: ChatApprovalSettings) {
        checkDirectories()
        Files.createDirectories(directory)
        check(Files.notExists(file, NOFOLLOW_LINKS) || Files.isRegularFile(file, NOFOLLOW_LINKS))
        val text = buildString {
            append("toolRulesVersion=1\n")
            append(KEY_MODE).append('=').append(settings.mode.name).append('\n')
            append(KEY_ALLOW_ROOT_LONG_TERM).append('=').append(settings.allowRootLongTerm).append('\n')
            append(ApprovalToolRulesCodec.encode(settings))
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        check(bytes.size <= MAX_BYTES)
        val temp = directory.resolve("$FILE_NAME-${UUID.randomUUID()}.tmp")
        try {
            FileChannel.open(temp, WRITE, CREATE_NEW, NOFOLLOW_LINKS).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    companion object {
        internal const val DIRECTORY = "chat-approval-v1"
        private const val FILE_NAME = "settings.properties"
        private const val KEY_MODE = "mode"
        private const val KEY_ALLOW_ROOT_LONG_TERM = "allowRootLongTerm"
        private const val MAX_BYTES = 1024 * 1024L
        private val locks = Array(16) { Any() }

        fun android(context: Context): ChatApprovalSettingsStore =
            ChatApprovalSettingsStore(context.noBackupFilesDir)
    }
}
