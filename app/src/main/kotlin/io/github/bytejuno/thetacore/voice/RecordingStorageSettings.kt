package io.github.bytejuno.thetacore.voice

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun RecordingStorageSettings(back: () -> Unit) {
    val strings = uiStrings()
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(context) { SpeechBucket.forApp(context) }
    var saved by remember { mutableStateOf<OssInfo?>(null) }
    var busy by remember { mutableStateOf(true) }
    var loaded by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var message by remember { mutableIntStateOf(0) }
    var bucket by remember { mutableStateOf("") }
    var region by remember { mutableStateOf(DEFAULT_OSS_REGION) }
    var prefix by remember { mutableStateOf(DEFAULT_OSS_PREFIX) }
    var international by remember { mutableStateOf(false) }
    val inputs = remember { mutableStateListOf("", "", "", "") }
    fun clearKeys() { inputs.indices.forEach { inputs[it] = "" } }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = 0
        scope.launch {
            try { action() }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: VoiceFailure) { message = failure.resource }
            catch (_: Exception) { message = R.string.oss_invalid }
            finally { busy = false }
        }
    }
    LaunchedEffect(store) {
        try {
            saved = withContext(Dispatchers.IO) { store.info() }
            saved?.target?.let {
                bucket = it.bucket
                region = it.region
                prefix = it.prefix
                international = it.international
            }
            loaded = true
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { message = R.string.oss_unavailable }
        finally { busy = false }
    }
    val enabled = loaded && !busy
    val pending = (saved?.pending ?: 0) > 0
    if (remove) ThetaDialog(
        title = strings.get(R.string.oss_remove),
        onDismissRequest = { remove = false }, dismissLabel = strings.get(R.string.cancel),
        confirmLabel = strings.get(R.string.oss_remove), confirmEnabled = enabled,
        onConfirm = {
            remove = false
            perform {
                val old = requireNotNull(saved)
                withContext(Dispatchers.IO) { store.clear(old) }
                clearKeys()
                saved = null
                back()
            }
        },
    ) { Text(strings.get(R.string.oss_remove_confirm)) }
    SettingsPage(strings.get(R.string.oss_title), back, canGoBack = !loaded || !busy) {
        SettingsHintText(strings.get(R.string.oss_notice))
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (pending) {
            SettingsHintText(strings.get(R.string.oss_pending_error))
            ThetaTextButton(enabled = enabled, onClick = { perform {
                saved = withContext(Dispatchers.IO) {
                    store.retry(OssFileApi())
                    store.info()
                }
            } }) { Text(strings.get(R.string.oss_retry)) }
        }
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OssField(R.string.oss_bucket, bucket, enabled && !pending) { bucket = it }
                OssField(R.string.oss_region, region, enabled && !pending) { region = it }
                OssField(R.string.oss_prefix, prefix, enabled && !pending) { prefix = it }
                SettingsSwitchRow(title = strings.get(R.string.oss_international), subtitle = strings.get(R.string.oss_location),
                    checked = international, enabled = enabled && !pending, onCheckedChange = { international = it })
                if (saved != null) SettingsHintText(strings.get(R.string.oss_kept))
                listOf(R.string.oss_id, R.string.oss_secret, R.string.oss_sts, R.string.oss_dash).forEachIndexed { i, label ->
                    OssField(label, inputs[i], enabled, true) { inputs[i] = it }
                }
            }
        }
        if (message != 0) SettingsHintText(strings.get(message))
        ThetaActionGroup {
            ThetaPrimaryButton(enabled = enabled, onClick = { perform {
                val next = OssTarget(bucket.trim(), region.trim(), prefix.trim().trim('/'), international)
                val keys = if (inputs.all { it.isBlank() }) null else OssKeys(
                    inputs[0].trim(), inputs[1].trim(), inputs[2].trim(), inputs[3].trim())
                val old = saved
                saved = withContext(Dispatchers.IO) { store.save(old, next, keys) }
                clearKeys()
                message = R.string.oss_saved
            } }) { Text(strings.get(R.string.oss_save)) }
            if (saved != null) ThetaTextButton(enabled = enabled && !pending,
                contentColor = MaterialTheme.colorScheme.error, onClick = { remove = true }) {
                Text(strings.get(R.string.oss_remove))
            }
        }
    }
}

@Composable
private fun OssField(label: Int, value: String, enabled: Boolean, secret: Boolean = false, change: (String) -> Unit) {
    val strings = uiStrings()
    ThetaTextField(value, { if (it.length <= if (secret) 8192 else 160) change(it) },
        modifier = Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, label = { Text(strings.get(label)) },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default)
}
