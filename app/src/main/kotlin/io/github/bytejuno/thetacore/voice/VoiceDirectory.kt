package io.github.bytejuno.thetacore.voice

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSearchField
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lives only while editing. Never expose key material through a saved state or a generated toString. */
internal class VoiceDraft(state: VoiceServiceState) {
    val config = mutableStateOf(state.config)
    val hasKey = state.hasKey
    val key = mutableStateOf("")
    val clearKey = mutableStateOf(false)
    fun replacement(): String? = key.value.takeIf { it.isNotEmpty() || clearKey.value }
}

internal class VoiceDrafts(private val service: VoiceService, initial: VoiceServiceState,
    private val profiles: Map<VoiceEngineMode, VoiceServiceState>) {
    var current by mutableStateOf(VoiceDraft(initial))
        private set
    private val drafts = mutableMapOf(initial.config.engine(service) to current).apply {
        if (service == VoiceService.INPUT && initial.config.asrEngine == VoiceEngineMode.SYSTEM &&
            VoiceEngineMode.OPENAI_COMPATIBLE !in profiles) {
            val openAI = VoiceEngineMode.OPENAI_COMPATIBLE
            put(openAI, VoiceDraft(initial.copy(config = initial.config.copy(asrEngine = openAI))))
        }
    }
    fun select(engine: VoiceEngineMode) {
        require(engine in service.modes)
        current = drafts.getOrPut(engine) {
            val defaults = if (service == VoiceService.INPUT) defaultInputConfig(engine) else defaultReadingConfig(engine)
            VoiceDraft(profiles[engine] ?: VoiceServiceState(defaults))
        }
    }
}

internal class VoicePreview(context: Context, private val store: OpenAiVoiceConfigStore, private val revision: Long,
    private val config: OpenAiVoiceConfig, private val key: String?, private val sample: String,
    private val rate: Float, val enabled: Boolean) {
    private var requested = config
    val reader = ReplyReader {
        val snapshot = requested
        OpenAiSpeechOutput({ store.preview(snapshot, key, revision) }, context.cacheDir)
    }
    val error: Int? get() = if (reader.failed) reader.error ?: R.string.voice_read_failed else null
    fun toggle(id: String) {
        if (!enabled) return
        if (reader.current == id) { reader.close(); return }
        requested = config.copy(ttsVoice = id)
        reader.toggle(id, sample, rate)
    }
    suspend fun load(): ReadingVoiceCatalog = withContext(Dispatchers.IO) {
        // The user may be browsing for a replacement after clearing the custom voice ID.
        val query = config.copy(ttsVoice = defaultReadingConfig(config.ttsEngine).ttsVoice)
        OpenAiVoiceClient().voices(store.preview(query, key, revision))
    }
}

@Composable
internal fun ColumnScope.VoiceDirectory(config: OpenAiVoiceConfig, preview: VoicePreview,
    choose: (String) -> Unit) {
    val strings = uiStrings()
    val list = rememberLazyListState()
    var query by remember { mutableStateOf("") }
    var remote by remember(preview) { mutableStateOf<ReadingVoiceCatalog?>(null) }
    var request by remember(preview) { mutableIntStateOf(0) }
    var loading by remember(preview) { mutableStateOf(false) }
    var failure by remember(preview) { mutableStateOf<Int?>(null) }
    var category by remember(preview) { mutableStateOf<ReadingVoiceGroup?>(null) }
    val all = remember(config, remote, strings) {
        voiceGroups(remote?.voices.orEmpty(), builtInVoices(config).map { it.localized(strings) })
    }
    val groups = remember(all, query, category) {
        all.filterKeys { category == null || category == it }
            .mapValues { filterVoices(it.value, query) }.filterValues { it.isNotEmpty() }
    }
    LaunchedEffect(preview, request) {
        if (request == 0) return@LaunchedEffect
        try { remote = preview.load() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: VoiceFailure) { failure = error.resource }
        catch (_: Exception) { failure = R.string.voice_remote_failed }
        finally { loading = false }
    }
    val error = failure ?: preview.error
    LaunchedEffect(query, category, remote, error) { list.scrollToItem(0) }
    ThetaSearchField(
        query = query,
        onQueryChange = { query = it.take(100) },
        placeholder = strings.get(R.string.speech_voice_search),
        modifier = Modifier.fillMaxWidth(),
    )
    if (config.ttsEngine.hasReadingCatalog) {
        ThetaSecondaryButton(enabled = !loading, modifier = Modifier.fillMaxWidth(), onClick = {
            loading = true
            category = null
            remote = null
            failure = null
            request++
        }) { Text(strings.get(if (loading) R.string.speech_loading else R.string.speech_load)) }
    }
    if (all.size > 1) {
        LazyRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { ThetaFilterChip(category == null, { category = null }, strings.get(R.string.speech_voices_all)) }
            items(ReadingVoiceGroup.entries.filter { it in all }) { group ->
                ThetaFilterChip(category == group, { category = group },
                    strings.get(group.filter))
            }
        }
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f).heightIn(max = 520.dp).selectableGroup(), state = list) {
        if (error != null) item { Text(strings.get(error), color = MaterialTheme.colorScheme.error) }
        if (remote?.partial == true) item { SettingsHintText(strings.get(R.string.speech_voices_partial)) }
        else if (remote?.voices?.isEmpty() == true) item { SettingsHintText(strings.get(R.string.speech_empty_remote)) }
        if (groups.isEmpty() && !loading) item { SettingsHintText(strings.get(R.string.speech_empty)) }
        ReadingVoiceGroup.entries.forEach { group ->
            val voices = groups[group] ?: return@forEach
            if (category == null) item { SettingsSectionTitle(strings.get(group.title, voices.size)) }
            items(voices, key = { it.id }) { voice ->
                VoiceItem(voice, config.ttsVoice == voice.id, preview, choose)
            }
        }
    }
}

@Composable
private fun VoiceItem(voice: ReadingVoice, selected: Boolean, preview: VoicePreview, choose: (String) -> Unit) {
    val strings = uiStrings()
    val playing = preview.reader.current == voice.id
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).selectable(selected, role = Role.RadioButton, onClick = { choose(voice.id) })
            .heightIn(min = 54.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.padding(horizontal = 10.dp)) { ThetaChoiceIndicator(selected, enabled = true) }
            Column(Modifier.weight(1f)) {
                Text(voice.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (selected) colors.primary else colors.onSurface, style = MaterialTheme.typography.bodyLarge)
                val detail = voice.description.ifBlank { if (voice.name == voice.id) "" else voice.id }
                if (detail.isNotBlank()) Text(detail, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        ThetaIconButton(onClick = { preview.toggle(voice.id) }, enabled = preview.enabled) {
            Icon(thetaIconPainter(if (playing) R.drawable.ic_chat_stop else R.drawable.ic_chat_speaker),
                if (playing) strings.get(R.string.voice_stop_read) else strings.get(R.string.speech_preview_name, voice.name),
                modifier = Modifier.size(20.dp), tint = if (playing) colors.primary else LocalContentColor.current)
        }
    }
}
