package io.github.bytejuno.thetacore.voice

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.memory.completeMemory
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*


internal class SpeechReviewActions(val enabled: Boolean, val pick: () -> Unit, val recognized: (String) -> Unit)

@Composable
internal fun rememberSpeechReview(enabled: Boolean, draft: String, append: (String) -> Unit): SpeechReviewActions {
    val config = remoteVoiceState()
    var file by remember { mutableStateOf<Uri?>(null) }
    var transcript by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (enabled && uri != null) file = uri
    }
    if (enabled && (file != null || transcript != null || failed)) {
        key(file, transcript, config.input.revision) {
            SpeechReviewDialog(file, transcript, config.fileInputs(), draft, append) {
                file = null
                transcript = null
                failed = false
            }
        }
    }
    return SpeechReviewActions(enabled && file == null && transcript == null, {
        try { picker.launch(arrayOf(AUDIO_MIME)) } catch (_: Exception) { failed = true }
    }) { words ->
        if (enabled) {
            if (config.input.config.reviewTranscript && file == null) transcript = words else append(words)
        }
    }
}

@Composable
internal fun SpeechReviewDialog(
    uri: Uri?, transcript: String?, profiles: List<VoiceServiceState>, draft: String,
    append: (String) -> Unit, close: () -> Unit,
) {
    val strings = uiStrings()
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf(profiles.firstOrNull()) }
    var audio by remember { mutableStateOf<List<ByteArray>?>(null) }
    var original by remember { mutableStateOf(transcript) }
    var edited by remember { mutableStateOf(transcript.orEmpty()) }
    var error by remember { mutableStateOf<Int?>(if (uri == null && transcript == null) R.string.file_voice_format else null) }
    var busy by remember { mutableStateOf(uri != null && profiles.isNotEmpty()) }
    var part by remember { mutableIntStateOf(0) }
    LaunchedEffect(uri) {
        if (uri == null || profiles.isEmpty()) return@LaunchedEffect
        try { audio = decodeVoiceFile(context, uri) }
        catch (cancel: CancellationException) { throw cancel }
        catch (failure: VoiceFailure) { error = failure.resource }
        catch (_: Exception) { error = R.string.file_voice_format }
        finally { busy = false }
    }
    val reviewing = original != null
    val fits = appendDictation(draft, edited).length <= 32_000
    fun upload() {
        val profile = selected ?: return
        val parts = audio ?: return
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val store = OpenAiVoiceConfigStore.forContext(context)
                val client = OpenAiVoiceClient()
                val result = transcribeParts(parts, { part = it }) { wav ->
                    withContext(Dispatchers.IO) { client.transcribe(store.fileCredentials(profile), wav) }
                }
                edited = result
                original = result
                audio = null
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: VoiceFailure) { error = failure.resource }
            catch (_: Exception) { error = R.string.voice_remote_failed }
            finally { busy = false; part = 0 }
        }
    }
    fun proofread() {
        if (busy || edited.length !in 2..4000) return
        val input = edited
        busy = true
        error = null
        scope.launch {
            try {
                val result = withTimeoutOrNull(30_000) {
                    completeMemory(context as ThetaApplication, correctionRequest(input))
                } ?: throw VoiceFailure(R.string.file_voice_correction_failed)
                edited = checkedCorrection(input, result)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { error = R.string.file_voice_correction_failed }
            finally { busy = false }
        }
    }
    ThetaDialog(
        title = strings.get(if (reviewing) R.string.file_voice_preview else R.string.file_voice_choose),
        onDismissRequest = close, dismissLabel = strings.get(R.string.cancel),
        confirmLabel = strings.get(if (reviewing) R.string.file_voice_insert else R.string.file_voice_upload),
        confirmEnabled = !busy && if (reviewing) edited.isNotBlank() && fits else selected != null && audio != null,
        onConfirm = {
            if (!busy && reviewing && edited.isNotBlank() && fits) { append(edited); close() }
            else if (!reviewing) upload()
        },
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (reviewing) {
                ThetaTextField(value = edited, onValueChange = { if (it.length <= 32_000) edited = it },
                    modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 8)
                Text(strings.get(R.string.file_voice_proofread_hint), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThetaTextButton(onClick = ::proofread, enabled = !busy && edited.length in 2..4000) {
                        Text(strings.get(R.string.file_voice_proofread))
                    }
                    ThetaTextButton(onClick = { edited = original.orEmpty(); error = null }, enabled = !busy && edited != original) {
                        Text(strings.get(R.string.file_voice_restore))
                    }
                }
                if (!fits) Text(strings.get(R.string.voice_draft_full), color = MaterialTheme.colorScheme.error)
            } else if (profiles.isEmpty()) Text(strings.get(R.string.file_voice_setup))
            else {
                Text(strings.get(R.string.file_voice_hint), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    profiles.forEach { option ->
                        ThetaFilterChip(selected == option, { selected = option }, option.config.asrModel, enabled = !busy)
                    }
                }
                selected?.let { Text(it.config.baseUrl, style = MaterialTheme.typography.bodySmall) }
                audio?.let { Text(strings.get(R.string.file_voice_parts, it.size)) }
            }
            if (busy) Text(if (part > 0) strings.get(R.string.file_voice_progress, part, audio?.size ?: part)
                else strings.get(if (reviewing) R.string.file_voice_checking else R.string.file_voice_decoding))
            error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
        }
    }
}
