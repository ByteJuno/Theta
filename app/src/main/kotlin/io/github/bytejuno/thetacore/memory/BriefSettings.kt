package io.github.bytejuno.thetacore.memory

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.memory.MemoryForgetPlan
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date
import kotlinx.coroutines.*

private val BriefSource.label get() = when (this) {
    BriefSource.WEB -> R.string.focus_web
    BriefSource.CHAT -> R.string.focus_chat
    BriefSource.NOTIFICATION -> R.string.focus_notification
    BriefSource.MEMORY -> R.string.focus_memory
    BriefSource.COLOROS -> R.string.focus_coloros
    BriefSource.CALENDAR -> R.string.focus_calendar
}
private val BriefSource.hint get() = when (this) {
    BriefSource.WEB -> R.string.focus_web_hint
    BriefSource.CHAT -> R.string.focus_chat_hint
    BriefSource.NOTIFICATION -> R.string.focus_notification_hint
    BriefSource.MEMORY -> R.string.focus_memory_hint
    BriefSource.COLOROS -> R.string.focus_coloros_hint
    BriefSource.CALENDAR -> R.string.focus_calendar_hint
}
internal fun stamp(time: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))

@Composable
internal fun HomeBriefing(edit: (String) -> Unit) {
    val host = LocalContext.current.applicationContext as? ThetaApplication ?: return
    HomeBriefingCard(host.briefings, onPause = { host.scheduleBriefings() }, edit = edit)
}

@Composable
internal fun HomeBriefingCard(store: BriefStore, onPause: suspend () -> Unit = {}, edit: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val state by store.state.collectAsState()
    val book = state ?: return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(book.revision) {
        while (isActive) {
            now = System.currentTimeMillis()
            delay(60_000)
        }
    }
    val note = book.homeNote(now, java.time.ZoneId.systemDefault()) ?: return
    val strings = uiStrings()
    var busy by remember(note.id) { mutableStateOf(false) }
    var failed by remember(note.id) { mutableStateOf(false) }
    fun submit(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    fun respond(status: BriefStatus) = submit {
        val changed = store.respond(note, status, System.currentTimeMillis())
        if (changed && status == BriefStatus.OPENED) edit(strings.get(R.string.focus_draft) + BRIEF_PARAGRAPH + note.reference())
    }
    val remaining = remember(book.policy, note.topic) { book.policy.withoutFollowedTopic(note.topic) }
    var confirming by remember(book.revision, note.id) { mutableStateOf(false) }
    if (confirming && remaining != null) {
        ThetaDialog(title = strings.get(R.string.focus_unfollow_title),
            onDismissRequest = { confirming = false }, dismissLabel = strings.get(R.string.memory_cancel),
            onDismiss = { confirming = false }, confirmLabel = strings.get(R.string.focus_unfollow),
            onConfirm = {
                confirming = false
                submit {
                    // The card can leave composition as soon as the store publishes its change.
                    withContext(NonCancellable) {
                        if (!store.unfollow(note, book.revision, System.currentTimeMillis())) failed = true
                        else if (!remaining.enabled) onPause()
                    }
                }
            }) {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(note.topic, style = MaterialTheme.typography.titleMedium)
                Text(strings.get(R.string.focus_unfollow_help))
                if (!remaining.enabled) Text(strings.get(R.string.focus_last_topic_help))
            }
        }
    }
    BriefCard(note, compact = true) {
        if (failed) Text(strings.get(R.string.focus_error), color = MaterialTheme.colorScheme.error)
        ThetaActionGroup {
            if (remaining != null) ThetaTextButton(onClick = { confirming = true }, enabled = !busy) {
                Text(strings.get(R.string.focus_unfollow))
            }
            ThetaTextButton(onClick = { respond(BriefStatus.IGNORED) }, enabled = !busy) { Text(strings.get(R.string.focus_ignore)) }
            ThetaTextButton(onClick = { respond(BriefStatus.OPENED) }, enabled = !busy) { Text(strings.get(R.string.focus_continue)) }
        }
    }
}

@Composable
internal fun BriefCard(
    note: Brief, compact: Boolean, showTopic: Boolean = true, actions: @Composable ColumnScope.() -> Unit = {},
) {
    val strings = uiStrings()
    var details by remember(note.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val label = when (note.status) {
                BriefStatus.ARCHIVED -> R.string.focus_archived
                BriefStatus.IGNORED -> R.string.focus_ignored
                else -> if (note.summary.isBlank()) R.string.focus_local else R.string.focus_generated
            }
            Text(strings.get(R.string.focus_timestamp, strings.get(label), stamp(note.time)), color = colors.primary, style = MaterialTheme.typography.labelMedium)
            if (showTopic) Text(note.topic.ifBlank { strings.get(R.string.focus_title) }, style = MaterialTheme.typography.titleMedium)
            if (note.hasTimeMatch) {
                Text(strings.get(R.string.focus_overlap), color = colors.primary, style = MaterialTheme.typography.labelLarge)
                note.signals.take(2).forEach { signal ->
                    val range = requireNotNull(signal.window)
                    Text(strings.get(R.string.focus_time_range, strings.get(signal.source.label),
                        stamp(range.start), stamp(range.end)), style = MaterialTheme.typography.bodySmall)
                }
            }
            val preview = note.summary.ifBlank { note.signals.joinToString(BRIEF_LINE) { it.text } }
            Text(preview, maxLines = if (details) Int.MAX_VALUE else if (compact) 3 else 6,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            if (details) note.signals.forEach { signal ->
                Text(strings.get(R.string.focus_timestamp, strings.get(signal.source.label), stamp(signal.time)), color = colors.primary,
                    style = MaterialTheme.typography.labelSmall)
                Text(signal.text, style = MaterialTheme.typography.bodySmall)
                if (signal.url.isNotBlank()) androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(signal.url, style = MaterialTheme.typography.labelSmall, color = colors.primary)
                }
            }
            ThetaTextButton(onClick = { details = !details }) {
                Text(strings.get(if (details) R.string.focus_hide else R.string.focus_details))
            }
            actions()
        }
    }
}

internal data class MemoryForgetPreview(val memory: MemoryForgetPlan, val briefs: BriefForgetPlan) {
    val hasMatches get() = memory.entries.isNotEmpty() || memory.blocks.isNotEmpty() || memory.history.isNotEmpty() || briefs.topics.isNotEmpty() ||
        briefs.notes.isNotEmpty() || briefs.research.isNotEmpty() || briefs.preference != null

    fun briefTexts(): List<String> = briefs.topics + listOfNotNull(briefs.preference) + briefs.notes.flatMap { note ->
        listOf(note.topic, note.summary) + note.signals.flatMap { listOf(it.text, it.url) }
    } + briefs.research.flatMap { listOf(it.slug, it.title, it.topic, it.content) }
}

@Composable
internal fun BriefExclusionsEditor(
    draft: BriefExclusionsDraft, enabled: Boolean, change: (BriefExclusionsDraft) -> Unit,
) {
    val strings = uiStrings()
    val packages = draft.packages
    SettingsDisclosure(
        strings.get(R.string.focus_exclusions),
        packages?.let { strings.get(R.string.focus_exclusions_count, it.size) }
            ?: strings.get(if (draft.tooLong) R.string.focus_exclusions_too_long else R.string.focus_exclusions_invalid),
        enabled = enabled,
    ) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ThetaTextField(draft.text, { change(draft.edit(it)) }, Modifier.fillMaxWidth(),
                enabled = enabled, minLines = 3, maxLines = 7, isError = packages == null,
                label = { Text(strings.get(R.string.focus_exclusions_label)) },
                supportingText = { Text(strings.get(R.string.focus_exclusions_hint)) })
            ThetaTextButton(onClick = { change(BriefExclusionsDraft(DEFAULT_BRIEF_EXCLUSIONS.sorted().joinToString(BRIEF_LINE))) },
                enabled = enabled && packages != DEFAULT_BRIEF_EXCLUSIONS) {
                Text(strings.get(R.string.focus_exclusions_reset))
            }
        }
    }
}

internal fun String.briefInputLimit() = toIntOrNull()?.takeIf { it in briefInputLimits }

@Composable
internal fun BriefInputEditor(book: BriefBook, value: String, enabled: Boolean, change: (String) -> Unit) {
    val strings = uiStrings()
    val recent = book.recentInputs(System.currentTimeMillis())
    val limit = value.briefInputLimit()
    val usage = if (recent.any { it.estimated }) R.string.focus_input_estimated else R.string.focus_input_used
    SettingsDisclosure(strings.get(R.string.focus_input_title),
        if (limit == null) strings.get(R.string.focus_input_invalid)
        else strings.get(usage, recent.sumOf { it.tokens.toLong() }, limit), enabled = enabled) {
        ThetaTextField(value, { if (it.length <= 7 && it.all { c -> c in '0'..'9' }) change(it) },
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), enabled = enabled, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), isError = limit == null,
            label = { Text(strings.get(R.string.focus_input_label)) },
            supportingText = { Text(strings.get(if (limit == null) R.string.focus_input_invalid else R.string.focus_input_help)) })
    }
}

@Composable
internal fun BriefSettings(host: ThetaApplication, back: () -> Unit) {
    val store = host.briefings
    val state by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    val strings = uiStrings()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf("") }
    var confirmTopic by remember { mutableStateOf<BriefTopicRemoval?>(null) }
    var showForget by remember { mutableStateOf(false) }
    var forgetQuery by remember { mutableStateOf("") }
    var includePreferences by remember { mutableStateOf(false) }
    var forgetPreview by remember { mutableStateOf<MemoryForgetPreview?>(null) }
    fun runAction(block: suspend () -> Int?) {
        if (busy) return
        busy = true
        scope.launch {
            try { message = block() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { message = R.string.focus_error }
            finally { busy = false }
        }
    }
    LaunchedEffect(store) { runAction { store.read(); null } }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BRIEF_MIME)) { uri ->
        if (uri != null) runAction {
            withContext(Dispatchers.IO) {
                val data = store.read().encode(export = true)
                requireNotNull(host.contentResolver.openOutputStream(uri, BRIEF_MODE)).bufferedWriter().use { it.write(data) }
            }
            R.string.focus_exported
        }
    }
    SettingsPage(strings.get(R.string.focus_title), back, canGoBack = !busy) {
        val book = state
        if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        message?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.primary) }
        if (book == null) return@SettingsPage
        val policy = book.policy
        var enabled by remember(policy) { mutableStateOf(policy.enabled) }
        var model by remember(policy) { mutableStateOf(policy.model) }
        var compareTimes by remember(policy) { mutableStateOf(policy.compareTimes) }
        var showOnHome by remember(policy) { mutableStateOf(policy.showOnHome) }
        var sources by remember(policy) { mutableStateOf(policy.sources) }
        var exclusions by remember(policy) {
            mutableStateOf(BriefExclusionsDraft(policy.excludedNotificationPackages.sorted().joinToString(BRIEF_LINE)))
        }
        val excludedPackages = exclusions.packages
        val invalidExclusions = BriefSource.NOTIFICATION in sources && excludedPackages == null
        var topics by remember(policy) { mutableStateOf(policy.topics.joinToString(BRIEF_LINE)) }
        var preference by remember(policy) { mutableStateOf(policy.preference) }
        var start by remember(policy) { mutableStateOf(policy.start.toString()) }
        var stop by remember(policy) { mutableStateOf(policy.stop.toString()) }
        var budget by remember(policy) { mutableStateOf(policy.budget.toString()) }
        var inputLimit by remember(policy) { mutableStateOf(policy.inputLimit.toString()) }
        val candidate = runCatching {
            BriefPolicy(enabled, sources, topics.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                preference, model, budget.toInt(), start.toInt(), stop.toInt(), showOnHome = showOnHome,
                inputLimit = if (model) requireNotNull(inputLimit.briefInputLimit()) else policy.inputLimit,
                compareTimes = compareTimes && sources.canCompareTimes(),
                excludedNotificationPackages = if (BriefSource.NOTIFICATION in sources) requireNotNull(excludedPackages)
                    else policy.excludedNotificationPackages)
        }.getOrNull()
        SettingsCard {
            SettingsSwitchRow(strings.get(R.string.focus_enabled), enabled, { enabled = it }, strings.get(R.string.focus_help), !busy)
            SettingsCardDivider()
            SettingsSwitchRow(strings.get(R.string.focus_model), model, { model = it }, strings.get(R.string.focus_model_hint), !busy)
            SettingsCardDivider()
            if (model) {
                BriefInputEditor(book, inputLimit, !busy) { inputLimit = it }
                SettingsCardDivider()
            }
            SettingsSwitchRow(strings.get(R.string.focus_show_on_home), showOnHome, { showOnHome = it },
                strings.get(R.string.focus_show_on_home_hint), !busy)
        }
        Text(strings.get(R.string.focus_sources), style = MaterialTheme.typography.titleSmall)
        SettingsCard {
            val showColorMemory = BriefSource.COLOROS in policy.sources || BriefSource.COLOROS in sources ||
                host.plugins.plugins.any { it.manifest.id == COLOR_MEMORY_PLUGIN }
            BriefSource.entries.filter { it != BriefSource.COLOROS || showColorMemory }.forEachIndexed { i, source ->
                if (i > 0) SettingsCardDivider()
                SettingsSwitchRow(strings.get(source.label), source in sources,
                    { on ->
                        sources = if (on) sources + source else sources - source
                        if (!sources.canCompareTimes()) compareTimes = false
                    }, strings.get(source.hint), !busy)
                if (source == BriefSource.NOTIFICATION && source in sources) {
                    BriefExclusionsEditor(exclusions, !busy) { exclusions = it }
                }
            }
            SettingsCardDivider()
            SettingsSwitchRow(strings.get(R.string.focus_compare_times), compareTimes, { compareTimes = it },
                strings.get(R.string.focus_compare_times_hint), !busy && sources.canCompareTimes())
        }
        SettingsCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ThetaTextField(topics, { if (it.length <= 740) topics = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text(strings.get(R.string.focus_topics)) }, minLines = 2,
                    supportingText = { Text(strings.get(R.string.focus_topic_help)) })
                ThetaTextField(preference, { if (it.length <= 300) preference = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text(strings.get(R.string.focus_preference)) })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThetaTextField(start, { if (it.length <= 2) start = it }, Modifier.weight(1f), enabled = !busy,
                        singleLine = true, label = { Text(strings.get(R.string.focus_start)) })
                    ThetaTextField(stop, { if (it.length <= 2) stop = it }, Modifier.weight(1f), enabled = !busy,
                        singleLine = true, label = { Text(strings.get(R.string.focus_stop)) })
                }
                ThetaTextField(budget, { if (it.length <= 1) budget = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    singleLine = true, label = { Text(strings.get(R.string.focus_budget)) })
                Text(strings.get(R.string.focus_time_help), style = MaterialTheme.typography.bodySmall)
                Text(strings.get(R.string.focus_today, if (LocalDate.now().toString() == book.day) book.used else 0, policy.budget))
                val error = when {
                    invalidExclusions && exclusions.tooLong -> R.string.focus_exclusions_too_long
                    invalidExclusions -> R.string.focus_exclusions_invalid
                    model && inputLimit.briefInputLimit() == null -> R.string.focus_input_invalid
                    candidate == null -> R.string.focus_invalid
                    enabled && BriefSource.WEB in sources && candidate.topics.isEmpty() -> R.string.focus_public_required
                    enabled && sources.isEmpty() -> R.string.focus_sources_required
                    else -> null
                }
                if (error != null) Text(strings.get(error), color = MaterialTheme.colorScheme.error)
                ThetaPrimaryButton(
                    onClick = { runAction {
                        store.configure(requireNotNull(candidate), expected = policy)
                        host.scheduleBriefings()
                        R.string.focus_saved
                    } }, enabled = !busy && error == null, modifier = Modifier.fillMaxWidth(),
                ) { Text(strings.get(R.string.focus_save)) }
                ThetaSecondaryButton(onClick = { runAction {
                    if (host.checkBriefings(manual = true) == null) R.string.focus_no_updates else R.string.focus_updated
                } }, enabled = !busy && candidate == policy && policy.enabled, modifier = Modifier.fillMaxWidth()) {
                    Text(strings.get(R.string.focus_check))
                }
            }
        }
        ResearchNotes(host, book.research, busy, ::runAction)
        BriefTopics(book, busy, saved = candidate == policy) { confirmTopic = it }
        Text(strings.get(R.string.focus_history), style = MaterialTheme.typography.titleSmall)
        if (book.notes.isNotEmpty()) {
            ThetaTextField(filter, { filter = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(strings.get(R.string.focus_filter)) })
        }
        book.notes.filter { it.topic.contains(filter, ignoreCase = true) }.forEach { note ->
            BriefCard(note, compact = false) {
                ThetaActionGroup {
                    if (note.status != BriefStatus.ARCHIVED) {
                        ThetaTextButton(onClick = { runAction {
                            store.mark(note.id, BriefStatus.ARCHIVED, System.currentTimeMillis())
                            null
                        } }, enabled = !busy) { Text(strings.get(R.string.focus_archive)) }
                    }
                    ThetaTextButton(onClick = { confirm = note.id }, enabled = !busy, contentColor = MaterialTheme.colorScheme.error) {
                        Text(strings.get(R.string.focus_delete))
                    }
                }
            }
        }
        SettingsCard {
            SettingsLink(strings.get(R.string.focus_export), null, enabled = !busy) { exporter.launch(BRIEF_FILENAME) }
            SettingsCardDivider()
            SettingsLink(strings.get(R.string.focus_forget_related), strings.get(R.string.focus_forget_related_hint),
                enabled = !busy && candidate == policy) { showForget = true }
            SettingsCardDivider()
            SettingsLink(strings.get(R.string.focus_forget), null, enabled = !busy) { confirm = "" }
        }
    }
    if (showForget) {
        fun closeForget() {
            if (busy) return
            showForget = false
            forgetQuery = ""
            includePreferences = false
            forgetPreview = null
        }
        val preview = forgetPreview
        ThetaDialog(title = strings.get(R.string.focus_forget_related), onDismissRequest = ::closeForget,
            confirmLabel = strings.get(if (preview == null) R.string.focus_forget_preview else R.string.memory_confirm),
            confirmEnabled = !busy && (preview?.hasMatches ?: (forgetQuery.trim().length >= 2)),
            dismissLabel = strings.get(R.string.memory_cancel), dismissEnabled = !busy,
            destructive = preview != null, wide = true, onConfirm = {
                runAction {
                    val memories = requireNotNull(host.hostTools().sessionStore).memories
                    val records = RelatedRecords(memories, store, host.memoryNotices) { host.scheduleBriefings() }
                    if (preview == null) {
                        forgetPreview = records.preview(forgetQuery, includePreferences)
                        null
                    } else {
                        val result = records.remove(preview, requireEnabled = false)
                        forgetPreview = null
                        when (result) {
                            ForgetOutcome.REMOVED -> {
                                showForget = false
                                forgetQuery = ""
                                includePreferences = false
                                filter = ""
                                R.string.focus_forgot_related
                            }
                            ForgetOutcome.PARTIAL -> R.string.focus_forget_partial
                            ForgetOutcome.CHANGED -> R.string.focus_forget_changed
                        }
                    }
                }
            }) {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ThetaTextField(forgetQuery, { value ->
                    forgetQuery = value.take(200)
                    forgetPreview = null
                }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text(strings.get(R.string.focus_forget_keyword)) })
                SettingsSwitchRow(strings.get(R.string.focus_forget_preferences), includePreferences, {
                    includePreferences = it
                    forgetPreview = null
                }, enabled = !busy)
                if (preview != null) ForgetMatches(preview)
                if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
                if (message in listOf(R.string.focus_forget_changed, R.string.focus_forget_partial, R.string.focus_error)) {
                    message?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    confirmTopic?.let { plan ->
        ThetaDialog(title = strings.get(R.string.focus_remove_topic),
            onDismissRequest = { confirmTopic = null }, confirmLabel = strings.get(R.string.memory_confirm),
            onConfirm = {
                confirmTopic = null
                runAction {
                    if (!store.removeTopic(plan)) R.string.focus_topic_changed else {
                        filter = ""
                        host.scheduleBriefings()
                        R.string.focus_topic_removed
                    }
                }
            }, dismissLabel = strings.get(R.string.memory_cancel), onDismiss = { confirmTopic = null }, destructive = true) {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(plan.title, style = MaterialTheme.typography.titleMedium)
                Text(strings.get(R.string.focus_remove_topic_help, plan.briefingIds.size, plan.research.size))
                plan.research.forEach { Text(strings.get(R.string.focus_timestamp, it.title, it.slug)) }
                if (plan.pausesUpdates) Text(strings.get(R.string.focus_last_topic_help))
            }
        }
    }
    confirm?.let { id ->
        val all = id.isEmpty()
        ThetaDialog(title = strings.get(if (all) R.string.focus_forget else R.string.focus_delete),
            onDismissRequest = { confirm = null }, confirmLabel = strings.get(R.string.memory_confirm),
            onConfirm = {
                confirm = null
                runAction {
                    store.forget(id.takeUnless { all })
                    if (all) { filter = ""; host.scheduleBriefings() }
                    R.string.memory_deleted
                }
            }, dismissLabel = strings.get(R.string.memory_cancel), onDismiss = { confirm = null }, destructive = true) {
            Text(strings.get(if (all) R.string.focus_forget_help else R.string.focus_delete_help))
        }
    }
}

@Composable
internal fun ForgetMatches(preview: MemoryForgetPreview) {
    val strings = uiStrings()
    if (!preview.hasMatches) Text(strings.get(R.string.focus_forget_no_matches))
    else {
        Text(strings.get(R.string.focus_forget_counts, preview.memory.entries.size,
            preview.memory.blocks.sumOf { it.lines.size }, preview.memory.history.size, preview.briefs.topics.size, preview.briefs.notes.size,
            preview.briefs.research.size))
        preview.memory.entries.forEach { Text(it.content, style = MaterialTheme.typography.bodySmall) }
        preview.memory.blocks.forEach { block ->
            Text(strings.get(memoryBlockLabel(block.original.key)), style = MaterialTheme.typography.labelMedium)
            block.lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        preview.memory.history.forEach { snapshot ->
            Text(strings.get(R.string.memory_history_remove, strings.get(memoryBlockLabel(snapshot.key)), snapshot.revision),
                style = MaterialTheme.typography.labelMedium)
            Text(snapshot.content, style = MaterialTheme.typography.bodySmall)
        }
        preview.briefs.topics.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        preview.briefs.notes.forEach { note ->
            Text(strings.get(R.string.focus_timestamp, note.topic.ifBlank { strings.get(R.string.focus_title) }, stamp(note.time)),
                style = MaterialTheme.typography.labelMedium)
            Text(note.summary.ifBlank { note.signals.joinToString(BRIEF_LINE) { it.text } },
                maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
        preview.briefs.research.forEach { note ->
            Text(strings.get(R.string.focus_timestamp, note.title, note.slug), style = MaterialTheme.typography.labelMedium)
            Text(note.content, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
        preview.briefs.preference?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text(strings.get(R.string.focus_forget_limits), style = MaterialTheme.typography.bodySmall)
        if (preview.briefs.pausesUpdates) Text(strings.get(R.string.focus_last_topic_help))
    }
}
