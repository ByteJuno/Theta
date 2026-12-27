package io.github.bytejuno.thetacore.backup

import android.content.Context
import io.github.bytejuno.thetacore.automation.ScheduledTaskStore
import io.github.bytejuno.thetacore.automation.TaskBookSerializer
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.ui.theme.ThemePreferenceSerializer
import io.github.bytejuno.thetacore.ui.theme.ThemePreferenceStore
import io.github.bytejuno.thetacore.voice.VoicePreferences
import io.github.bytejuno.thetacore.voice.VoiceSerializer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Properties
import okio.Buffer

// Only typed, non-credential settings are serialized. No private directory traversal or
// encrypted provider/MCP/remote-control record is ever passed to the archive engine.
internal fun backupConfiguration(context: Context): List<BackupTarget> {
    val root = context.noBackupFilesDir.canonicalFile
    // Match the process owners' original Context path when accessing their singleton caches.
    val ownerRoot = context.noBackupFilesDir
    fun config(name: String, snapshot: (File) -> Unit, validate: (File) -> Unit) = BackupTarget(
        "config/$name", BackupSection.CONFIG, File(root, name), snapshot = snapshot, validate = validate, generated = true)
    return listOf(
        config("theme-preferences.json", { output -> runBlocking {
            val buffer = Buffer()
            ThemePreferenceSerializer().writeTo(ThemePreferenceStore(ownerRoot).current(), buffer)
            output.writeBytes(buffer.readByteArray())
        } }, { file -> runBlocking { ThemePreferenceSerializer().readFrom(Buffer().write(file.readBytes())) }; Unit }),
        config("chat-persona.json", { output -> runBlocking {
            output.outputStream().use { PersonaSerializer.writeTo(PersonaSettings(ownerRoot).current(), it) }
        } }, { file -> runBlocking { file.inputStream().use { PersonaSerializer.readFrom(it) } }; Unit }),
        config(AssistantPromptSettings.FILE_NAME, { output ->
            output.writeBytes(AssistantPromptCodec.encode(AssistantPromptSettings(ownerRoot).current()))
        }, { file -> AssistantPromptCodec.decode(file.readBytes()); Unit }),
        config("voice-preferences", { output -> runBlocking {
            val buffer = Buffer()
            VoiceSerializer.writeTo(VoicePreferences.inDirectory(ownerRoot).data.first(), buffer)
            output.writeBytes(buffer.readByteArray())
        } }, { file -> runBlocking { VoiceSerializer.readFrom(Buffer().write(file.readBytes())) }; Unit }),
        config("scheduled-tasks.json", { output -> runBlocking {
            val book = ScheduledTaskStore(ownerRoot).read()
            output.outputStream().use { TaskBookSerializer.writeTo(book.copy(tasks = book.tasks.map {
                it.withoutRunOwner().copy(activeToken = null, lastToken = null, pendingTrial = null,
                    pendingEventToken = null, pendingEventContext = null, runs = emptyList(),
                    activeModel = null, activeDispatch = null, stopRequested = false)
            }), it) }
        } }, { file -> runBlocking { file.inputStream().use { TaskBookSerializer.readFrom(it) } }; Unit }),
        config("learning-proposals.json", { output -> runBlocking {
            val book = io.github.bytejuno.thetacore.memory.LearningProposalStore(ownerRoot).read()
            output.outputStream().use { io.github.bytejuno.thetacore.memory.LearningProposalSerializer.writeTo(book, it) }
        } }, { file -> runBlocking { file.inputStream().use { io.github.bytejuno.thetacore.memory.LearningProposalSerializer.readFrom(it) } }; Unit }),
        config("chat-approval-v1/settings.properties", { output ->
            val settings = ChatApprovalSettingsStore(ownerRoot).ensureLoaded()
            require(!settings.rulesUnavailable)
            output.writeText("toolRulesVersion=1\nmode=${settings.mode.name}\nallowRootLongTerm=false\n" +
                ApprovalToolRulesCodec.encode(settings.copy(allowRootLongTerm = false)), Charsets.UTF_8)
        }, { file ->
            val props = Properties().apply { file.reader().use { load(it) } }
            val mode = io.github.bytejuno.thetacore.agent.ledger.ApprovalMode.valueOf(props.getProperty("mode"))
            require(props.getProperty("allowRootLongTerm") == "false")
            ApprovalToolRulesCodec.decode(props, ChatApprovalSettings(mode = mode)); Unit
        }),
        BackupTarget("config/language.xml", BackupSection.CONFIG,
            File(File(context.applicationInfo.dataDir).canonicalFile, "shared_prefs/locale_pack.xml"),
            snapshot = { output ->
                val value = context.getSharedPreferences("locale_pack", Context.MODE_PRIVATE).getString("selected", null)
                output.writeText(languageXml(value))
            }, validate = { file -> readLanguageXml(file); Unit }, generated = true),
    )
}

private fun languageXml(value: String?): String {
    if (value == null) return "<?xml version=\"1.0\" encoding=\"utf-8\"?><map/>"
    require(value.matches(Regex("[a-zA-Z0-9_.-]+/[a-zA-Z0-9_-]+")))
    return "<?xml version=\"1.0\" encoding=\"utf-8\"?><map><string name=\"selected\">$value</string></map>"
}

private fun readLanguageXml(file: File): String {
    val text = file.readText()
    require(text.length <= 1024)
    val value = Regex("<string name=\"selected\">([a-zA-Z0-9_.-]+/[a-zA-Z0-9_-]+)</string>").find(text)?.groupValues?.get(1)
    require(languageXml(value) == text)
    return text
}
