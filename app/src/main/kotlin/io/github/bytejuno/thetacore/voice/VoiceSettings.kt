package io.github.bytejuno.thetacore.voice

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.entry.WakeupDestination
import io.github.bytejuno.thetacore.entry.WakeupPreference
import io.github.bytejuno.thetacore.entry.WakeupPreferences
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSlider
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.ThetaPairedActions
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun openDefaultAssistantSettings(
    context: Context,
    launch: (Intent) -> Unit = { context.startActivity(it) },
): Boolean = defaultAssistantSettingsIntents(context).any { intent ->
    runCatching { launch(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}

@Composable
internal fun voiceStore(): DataStore<VoicePreference> {
    val context = LocalContext.current.applicationContext
    return remember(context) { VoicePreferences.inDirectory(context.noBackupFilesDir) }
}

@Composable
internal fun voicePreference(store: DataStore<VoicePreference>): VoicePreference? {
    val data = remember(store) { store.data.map<VoicePreference, VoicePreference?> { it }.catch { error ->
        if (error is IOException) emit(null) else throw error
    } }
    return data.collectAsState(initial = null).value
}

@Composable
internal fun VoiceSettings(back: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = voiceStore()
    var preference by remember(store) { mutableStateOf<VoicePreference?>(null) }
    var loading by remember(store) { mutableStateOf(true) }
    var loadFailed by remember(store) { mutableStateOf(false) }
    LaunchedEffect(store) {
        try {
            store.data.collect { preference = it; loading = false; loadFailed = false }
        } catch (error: IOException) { loading = false; loadFailed = true }
    }
    val wakeupStore = remember(context) { WakeupPreferences.inDirectory(context.noBackupFilesDir) }
    val wakeupPreference by wakeupStore.state.collectAsState()
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    fun update(change: (VoicePreference) -> VoicePreference) {
        scope.launch {
            try { store.updateData { change(it) }; failed = false }
            catch (_: IOException) { failed = true }
        }
    }
    fun updateWakeup(next: WakeupPreference) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { wakeupStore.save(next) }
                failed = false
            } catch (_: IOException) {
                failed = true
            }
        }
    }
    VoiceSettingsContent(
        preference = preference,
        failed = failed || loadFailed,
        loading = loading,
        update = ::update,
        back = back,
        wakeupPreference = wakeupPreference,
        onWakeupChange = ::updateWakeup,
    )
}

@Composable
internal fun VoiceSettingsContent(preference: VoicePreference?, failed: Boolean,
    update: ((VoicePreference) -> VoicePreference) -> Unit, back: () -> Unit,
    createOutput: (() -> SpeechOutput)? = null,
    wakeupPreference: WakeupPreference? = null,
    onWakeupChange: ((WakeupPreference) -> Unit)? = null,
    loading: Boolean = false,
) {
    val strings = uiStrings()
    val context = LocalContext.current.applicationContext
    val outputFactory by rememberUpdatedState(createOutput)
    val remote = remoteVoiceState()
    val reader = remember(
        context,
        if (createOutput == null) remote.reading else null,
        if (createOutput == null) remote.loaded else true,
        if (createOutput == null) remote.error else null,
    ) {
        ReplyReader { outputFactory?.invoke() ?: voiceSpeechOutput(context, remote) }
    }
    val previewKey = remember { Any() }
    var customSample by remember { mutableStateOf(false) }
    var sampleText by remember { mutableStateOf("") }
    ReleaseVoiceOnExit(reader, reader::close)
    LaunchedEffect(preference?.enabled, preference?.ratePercent) { reader.close() }
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val techSource = remember { MutableInteractionSource() }
    var editing by remember { mutableStateOf<VoiceService?>(null) }
    val service = editing
    if (service != null) {
        VoiceServiceEditor(remote, service, close = { editing = null },
            sample = sampleText.takeIf { customSample && it.isNotBlank() } ?: strings.get(R.string.system_settings_voice_sample),
            rate = (preference?.ratePercent ?: 100) / 100f, canPreview = preference?.enabled == true)
        return
    }
    SettingsPage(strings.get(R.string.voice_title), back) {
        VoiceServiceLinks(remote) { selected ->
            reader.close()
            editing = selected
        }
        SettingsHintText(strings.get(R.string.voice_hold_hint))
        if (loading) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (!loading && (preference == null || failed)) {
            SettingsCard {
                Text(
                    strings.get(R.string.voice_preferences_unavailable),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (preference != null) {
            SettingsSectionTitle(strings.get(R.string.voice_section_reading))
            SettingsCard {
                SettingsSwitchRow(
                    title = strings.get(R.string.voice_enable),
                    checked = preference.enabled,
                    onCheckedChange = { on -> update { it.copy(enabled = on, autoSpeak = on && it.autoSpeak) } },
                )
                SettingsCardDivider()
                var rate by remember(preference.ratePercent) { mutableFloatStateOf(preference.ratePercent.toFloat()) }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val locale = LocalConfiguration.current.locales[0]
                    val multiplier = remember(rate, locale) {
                        java.text.NumberFormat.getNumberInstance(locale).apply {
                            minimumFractionDigits = 1; maximumFractionDigits = 2
                        }.format(rate.roundToInt() / 100.0)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(strings.get(R.string.system_settings_voice_rate), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                            color = if (preference.enabled) colors.onSurface else colors.disabledContentColor)
                        val pillBg = if (preference.enabled) colors.primaryContainer else colors.surfaceContainerHigh
                        val pillFg = if (preference.enabled) colors.onPrimaryContainer else colors.disabledContentColor
                        if (tokens.hyper) {
                            WithSafeSquircle {
                                Box(Modifier.squircleSurface(color = pillBg, cornerRadius = thetaCorner(Corner.TAG)).padding(horizontal = 9.dp, vertical = 3.dp)) {
                                    Text(strings.get(R.string.system_settings_voice_multiplier, multiplier),
                                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = pillFg)
                                }
                            }
                        } else {
                            Text(strings.get(R.string.system_settings_voice_multiplier, multiplier),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (preference.enabled) colors.onSurface else colors.disabledContentColor)
                        }
                    }
                    ThetaSlider(
                        value = rate,
                        onValueChange = { reader.close(); rate = it },
                        valueRange = 50f..200f,
                        steps = 5,
                        enabled = preference.enabled,
                        onValueChangeFinished = {
                            val selected = rate.roundToInt()
                            update { it.copy(ratePercent = selected) }
                        },
                    )
                    // Separate wrapping areas keep 100% centered one third along the 50–200% range.
                    Row(Modifier.fillMaxWidth()) {
                        Text(strings.get(R.string.system_settings_voice_slow), Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (preference.enabled) colors.onSurfaceVariant else colors.disabledContentColor)
                        Text(strings.get(R.string.system_settings_voice_standard), Modifier.weight(2f),
                            textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall,
                            color = if (preference.enabled) colors.onSurfaceVariant else colors.disabledContentColor)
                        Text(strings.get(R.string.system_settings_voice_fast), Modifier.weight(3f),
                            textAlign = TextAlign.End, style = MaterialTheme.typography.labelSmall,
                            color = if (preference.enabled) colors.onSurfaceVariant else colors.disabledContentColor)
                    }
                    val sample = sampleText.takeIf { customSample && it.isNotBlank() }
                        ?: strings.get(R.string.system_settings_voice_sample)
                    val playLabel = strings.get(if (reader.current != null) R.string.voice_stop_read else R.string.system_settings_voice_preview)
                    val sampleLabel = strings.get(if (customSample) R.string.voice_use_default_sample else R.string.voice_custom_sample)
                    ThetaPairedActions(listOf(playLabel, sampleLabel)) { button ->
                        ThetaSecondaryButton(modifier = button, enabled = preference.enabled, onClick = {
                            reader.toggle(previewKey, sample, rate.roundToInt() / 100f)
                        }) { Text(playLabel, textAlign = TextAlign.Center) }
                        ThetaSecondaryButton(modifier = button, enabled = preference.enabled, onClick = {
                            reader.close()
                            customSample = !customSample
                        }) { Text(sampleLabel, textAlign = TextAlign.Center) }
                    }
                    if (reader.failed) Text(strings.get(reader.error ?: R.string.system_settings_voice_unavailable),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    ThetaExpandable(customSample) {
                        ThetaTextField(value = sampleText, onValueChange = {
                            reader.close()
                            sampleText = it.take(500)
                        }, modifier = Modifier.fillMaxWidth(), enabled = preference.enabled, maxLines = 3,
                            label = { Text(strings.get(R.string.voice_sample_text)) })
                    }
                }
                SettingsCardDivider()
                SettingsSwitchRow(title = strings.get(R.string.voice_auto_speak),
                    subtitle = strings.get(R.string.voice_auto_speak_hint),
                    checked = preference.autoSpeak, enabled = preference.enabled,
                    onCheckedChange = { on -> update { it.copy(autoSpeak = it.enabled && on) } })
            }
        }
        if (wakeupPreference != null && onWakeupChange != null) {
            val context = LocalContext.current
            var micGranted by remember(context) {
                mutableStateOf(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            }
            val requestMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                micGranted = granted
            }
            LifecycleResumeEffect(context) {
                micGranted = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                onPauseOrDispose {}
            }
            var techExpanded by rememberSaveable { mutableStateOf(false) }
            var assistantSettingsFailed by remember { mutableStateOf(false) }
            SettingsSectionTitle(strings.get(R.string.wakeup_settings_section))
            SettingsCard {
                SettingsLink(
                    title = strings.get(R.string.voice_default_assistant_settings),
                    summary = null,
                    onClick = { assistantSettingsFailed = !openDefaultAssistantSettings(context) },
                )
                if (assistantSettingsFailed) {
                    Text(strings.get(R.string.voice_default_assistant_settings_unavailable),
                        Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                SettingsCardDivider()
                Text(
                    strings.get(R.string.wakeup_destination_title),
                    Modifier.fillMaxWidth().padding(start = tokens.pageInset, end = tokens.pageInset, top = 12.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SettingsRadioRow(
                    label = strings.get(R.string.wakeup_destination_quick_ask),
                    subtitle = strings.get(R.string.wakeup_destination_quick_ask_desc),
                    selected = wakeupPreference.destination == WakeupDestination.QUICK_ASK,
                    onClick = { onWakeupChange(wakeupPreference.copy(destination = WakeupDestination.QUICK_ASK)) },
                )
                SettingsCardDivider()
                SettingsRadioRow(
                    label = strings.get(R.string.wakeup_destination_full_chat),
                    subtitle = strings.get(R.string.wakeup_destination_full_chat_desc),
                    selected = wakeupPreference.destination == WakeupDestination.FULL_CHAT,
                    onClick = { onWakeupChange(wakeupPreference.copy(destination = WakeupDestination.FULL_CHAT)) },
                )
                SettingsCardDivider()
                SettingsSwitchRow(
                    title = strings.get(R.string.wakeup_auto_voice_title),
                    subtitle = strings.get(R.string.wakeup_auto_voice_user_desc),
                    checked = wakeupPreference.autoStartVoice,
                    onCheckedChange = { on -> onWakeupChange(wakeupPreference.copy(autoStartVoice = on)) },
                )
                SettingsCardDivider()
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SettingsStatusBadge(
                        strings.get(if (micGranted) R.string.voice_mic_status_granted else R.string.voice_mic_status_denied),
                        positive = micGranted,
                    )
                    if (!micGranted) {
                        ThetaSecondaryButton(onClick = { requestMic.launch(Manifest.permission.RECORD_AUDIO) }) {
                            Text(strings.get(R.string.voice_mic_open_settings))
                        }
                    }
                    val hyper = LocalThetaThemeTokens.current.hyper
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .hyperPressScale(true, techSource)
                            .clickable(interactionSource = techSource, indication = if (hyper) null else LocalIndication.current) { techExpanded = !techExpanded }.padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            strings.get(R.string.wakeup_tech_details),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        ThetaExpandChevron(techExpanded)
                    }
                    ThetaExpandable(techExpanded) {
                        Text(
                            strings.get(R.string.wakeup_tech_details_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
