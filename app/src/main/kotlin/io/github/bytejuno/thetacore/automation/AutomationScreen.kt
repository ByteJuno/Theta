package io.github.bytejuno.thetacore.automation

import io.github.bytejuno.thetacore.settings.SettingsTabBody
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.ui.theme.ThetaRowArrow
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.tabularNums
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.provider.ModelPurpose
import io.github.bytejuno.thetacore.provider.ProviderCatalog
import io.github.bytejuno.thetacore.provider.ProviderModelSheet
import io.github.bytejuno.thetacore.provider.QuickModelChoice
import io.github.bytejuno.thetacore.provider.reasoningChoices
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsOptions
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.chat.ChatChoiceDirectory
import io.github.bytejuno.thetacore.chat.ChatChoiceRow
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.uiStrings
import java.time.*
import kotlinx.coroutines.*

@Composable
internal fun AutomationScreen(
    host: ThetaApplication,
    back: () -> Unit,
) {
    val runtime = host.automation
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    var book by remember { mutableStateOf<TaskBook?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var preset by rememberSaveable { mutableStateOf<TaskPreset?>(null) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var createdId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<ScheduledTask?>(null) }
    var feedback by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(runtime) {
        try {
            runtime.tasks.initialize()
            runtime.tasks.store.data.collect { book = it }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = R.string.automation_storage_error }
    }
    fun mutate(message: Int?, newId: String? = null, action: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null; feedback = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                createdId = newId
                editing = false
                deleting = null
                feedback = message
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: StaleTaskRun) { feedback = R.string.task_stop_stale }
            catch (_: IllegalArgumentException) { error = R.string.automation_invalid }
            catch (_: Exception) { error = R.string.automation_storage_error }
            finally { busy = false }
        }
    }
    LaunchedEffect(feedback) {
        if (feedback != null) { delay(3000); feedback = null }
    }
    var lastEditId by remember { mutableStateOf<String?>(null) }
    var lastEditTask by remember { mutableStateOf<ScheduledTask?>(null) }
    var lastPreset by remember { mutableStateOf<TaskPreset?>(null) }
    SideEffect {
        if (editing) {
            lastEditId = editId
            lastEditTask = book?.tasks?.firstOrNull { it.id == editId }
            lastPreset = preset
        }
    }
    fun startEditor(task: ScheduledTask?, template: TaskPreset?) {
        if (busy) return
        feedback = null
        error = null
        editId = task?.id
        preset = template
        editing = true
    }
    io.github.bytejuno.thetacore.ui.theme.ThetaSubpageTransition(
        targetState = editing,
        depthOf = { if (it) 1 else 0 },
    ) { isEditing ->
        if (isEditing) {
            val activeEditId = if (editing) editId else lastEditId
            val task = activeEditId?.let { id -> book?.tasks?.firstOrNull { it.id == id } ?: lastEditTask?.takeIf { it.id == id } }
            val activePreset = if (editing) preset else lastPreset
            if (activeEditId != null && task == null) {
                SettingsPage(strings.get(R.string.automation_edit), { editing = false }) {
                    if (book == null && error == null) ThetaLinearProgress(Modifier.fillMaxWidth())
                    else Text(strings.get(error ?: R.string.task_center_missing_task))
                }
            } else AutomationEditor(
                loadChoices = { loadAutomationChoices(host) }, task = task, preset = activePreset,
                busy = busy, error = error,
                back = { if (!busy) { editing = false; error = null } },
                save = { saved ->
                    mutate(R.string.task_center_notice_saved, saved.id.takeIf { task == null }) {
                        runtime.tasks.save(saved)
                        runCatching { host.chat.syncTaskArchiveMetadata(saved.id, saved.name, saved.channel, saved.groupId) }
                    }
                },
            )
        } else {
            TaskCenter(book, busy, error, feedback, back, TaskControls(
                add = { startEditor(null, it) }, edit = { startEditor(it, null) },
                toggle = { task, enabled ->
                    if (enabled && !task.isEventDriven && task.schedule.kind == ScheduleKind.ONCE && task.schedule.next(Instant.now()) == null) {
                        error = R.string.task_center_expired
                    } else mutate(if (enabled) R.string.task_center_notice_on else R.string.task_center_notice_off) {
                        if (!runtime.tasks.enable(task, enabled)) throw StaleTaskRun()
                    }
                },
                trial = { task -> mutate(null) { runtime.tasks.trial(task.id) } },
                stop = { task ->
                    val notice = if (task.activeToken == null) R.string.task_stop_withdrawn else null
                    mutate(notice) { if (!runtime.tasks.stop(task)) throw StaleTaskRun() }
                },
                delete = { deleting = it },
                archive = host.chat::taskArchivePage,
                saveNotebook = { task, value ->
                    val saved = withContext(Dispatchers.IO) { runtime.tasks.saveNotebook(task, value) }
                    if (saved) { error = null; feedback = R.string.task_notebook_done }
                    saved
                },
                result = { session -> host.startActivity(automationSessionIntent(host, session)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) },
                followUp = { session ->
                    scope.launch {
                        host.chat.followUpArchivedSession(session).join()
                        host.startActivity(automationSessionIntent(host, session)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                },
                deleteArchive = { session -> host.chat.deleteArchivedSession(session) },
                groupNames = host.chat.state.collectAsState().value.groups.associate { it.id to it.name },
            ), createdId = createdId, onCreatedShown = { createdId = null })
        }
    }
    deleting?.let { task ->
        ThetaConfirmDialog(
            title = strings.get(R.string.automation_delete),
            message = strings.get(R.string.automation_delete_confirm, task.name),
            confirmLabel = strings.get(R.string.automation_delete),
            dismissLabel = strings.get(R.string.cancel),
            confirmEnabled = !busy,
            dismissEnabled = !busy,
            destructive = true,
            onConfirm = { mutate(R.string.task_center_notice_deleted) { runtime.tasks.delete(task.id) } },
            onDismiss = { if (!busy) deleting = null },
        )
    }
}

private class StaleTaskRun : Exception()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AutomationEditor(
    loadChoices: suspend () -> AutomationChoices,
    task: ScheduledTask?,
    busy: Boolean,
    error: Int?,
    back: () -> Unit,
    save: (ScheduledTask) -> Unit,
    preset: TaskPreset? = null,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val deviceZone = remember { ZoneId.systemDefault().id }
    var name by rememberSaveable { mutableStateOf(task?.name ?: preset?.let { strings.get(it.title) }.orEmpty()) }
    var prompt by rememberSaveable { mutableStateOf(task?.prompt ?: preset?.let { strings.get(it.prompt) }.orEmpty()) }
    var eventMode by rememberSaveable { mutableStateOf(task?.isEventDriven == true) }
    var eventKind by rememberSaveable { mutableStateOf(task?.trigger?.kind?.name ?: EventTriggerKind.CHARGING.name) }
    var eventEdge by rememberSaveable { mutableStateOf(task?.trigger?.edge?.name ?: EventTriggerKind.CHARGING.defaultEdge().name) }
    var eventBattery by rememberSaveable { mutableStateOf((task?.trigger?.batteryPercent ?: DEFAULT_BATTERY_PERCENT).toString()) }
    var eventTransport by rememberSaveable { mutableStateOf(task?.trigger?.networkTransport?.name ?: NetworkTransportFilter.WIFI.name) }
    var eventPackage by rememberSaveable { mutableStateOf(task?.trigger?.packageFilter.orEmpty()) }
    var eventText by rememberSaveable { mutableStateOf(task?.trigger?.textContains.orEmpty()) }
    var eventCooldown by rememberSaveable { mutableStateOf((task?.trigger?.cooldownMinutes ?: DEFAULT_TRIGGER_COOLDOWN_MINUTES).toString()) }
    var eventMaxTriggers by rememberSaveable { mutableStateOf(task?.trigger?.maxTriggers?.toString().orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(task?.schedule?.kind?.name ?: preset?.kind?.name ?: ScheduleKind.DAILY.name) }
    var time by rememberSaveable { mutableStateOf(task?.schedule?.time ?: preset?.time ?: LocalTime.of(9, 0).toString()) }
    var date by rememberSaveable { mutableStateOf(task?.schedule?.date ?: LocalDate.now().plusDays(1).toString()) }
    var zone by rememberSaveable { mutableStateOf(task?.schedule?.zone ?: deviceZone) }
    var customZoneMode by rememberSaveable {
        mutableStateOf(zone != deviceZone && zone !in COMMON_TIME_ZONES)
    }
    var weekdays by rememberSaveable { mutableStateOf(task?.schedule?.weekdays?.sorted() ?: listOf(1)) }
    var interval by rememberSaveable { mutableStateOf((task?.schedule?.intervalMinutes ?: 60).toString()) }
    var cron by rememberSaveable { mutableStateOf(task?.schedule?.cron ?: WEEKDAY_CRON) }
    var delivery by rememberSaveable { mutableStateOf(task?.delivery ?: TaskDelivery.ALWAYS) }
    var toolsOpen by rememberSaveable { mutableStateOf(false) }
    var channel by rememberSaveable { mutableStateOf(task?.channel ?: true) }
    var groupId by rememberSaveable { mutableStateOf(task?.groupId) }
    var reuseSession by rememberSaveable { mutableStateOf(task?.reuseSession == true) }
    var retentionLimit by rememberSaveable { mutableStateOf(task?.retentionLimit ?: DEFAULT_TASK_RETENTION) }
    var skipUnchanged by rememberSaveable { mutableStateOf(task?.skipUnchangedArchive ?: true) }
    var toolNames by rememberSaveable { mutableStateOf(task?.toolScope?.encoded()) }
    val toolScope = remember(toolNames) { TaskToolScope.decode(toolNames) }
    var provider by rememberSaveable { mutableStateOf(task?.model?.providerId) }
    var model by rememberSaveable { mutableStateOf(task?.model?.modelId) }
    var followDefault by rememberSaveable { mutableStateOf(task?.followDefault == true) }
    var effort by rememberSaveable { mutableStateOf(if (task == null) QuickModelChoice.CONFIGURED else task.reasoning) }
    var persona by rememberSaveable { mutableStateOf(task?.personaId) }
    var modelSheet by remember { mutableStateOf(false) }
    var personaSheet by remember { mutableStateOf(false) }
    var groupSheet by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf(ProviderCatalog()) }
    var models by remember { mutableStateOf<List<Pair<ModelRef, String>>>(emptyList()) }
    var personas by remember { mutableStateOf<List<Pair<String?, String>>>(emptyList()) }
    var groups by remember { mutableStateOf<List<io.github.bytejuno.thetacore.agent.ledger.SessionGroup>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var timeField by remember { mutableStateOf<Int?>(null) }
    var quietEnabled by rememberSaveable { mutableStateOf(task?.schedule?.quiet != null) }
    var exact by rememberSaveable { mutableStateOf(task?.schedule?.exactWakeup == true) }
    var quietStart by rememberSaveable { mutableStateOf(task?.schedule?.quiet?.start?.toString() ?: QUIET_START) }
    var quietEnd by rememberSaveable { mutableStateOf(task?.schedule?.quiet?.end?.toString() ?: QUIET_END) }
    var policy by rememberSaveable { mutableStateOf(task?.schedule?.latePolicy() ?: LatePolicy.WINDOW) }
    var window by rememberSaveable { mutableStateOf((task?.schedule?.catchUpMinutes?.takeIf { it > 0 } ?: DEFAULT_CATCH_UP_MINUTES).toString()) }
    var showDatePicker by remember { mutableStateOf(false) }
    var dstExpanded by rememberSaveable { mutableStateOf(false) }
    val dstSource = remember { MutableInteractionSource() }
    LaunchedEffect(Unit) {
        try {
            val choices = loadChoices()
            catalog = choices.catalog
            models = catalog.providers.filter { it.connection.enabled }.flatMap { p -> p.models.filter { it.chat }.map {
                ModelRef(p.connection.providerId, it.modelId) to strings.get(R.string.automation_model_label, p.connection.displayName, it.label)
            } }
            personas = choices.personas
            groups = choices.groups
            if (groupId != null && groups.none { it.id == groupId }) groupId = null
            if (provider == null) {
                val default = catalog.bindings.activeChatModelRef?.takeIf { ref -> models.any { it.first == ref } }
                provider = default?.providerId
                model = default?.modelId
            }
            loaded = true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { loadFailed = true }
    }
    val zoneChoices = remember(deviceZone, strings) {
        val base = buildList {
            add(deviceZone to strings.get(R.string.automation_zone_device, deviceZone))
            COMMON_TIME_ZONES.filterNot { it == deviceZone }.forEach { id -> add(id to id) }
            add(CUSTOM_TIME_ZONE_KEY to strings.get(R.string.automation_zone_custom))
        }
        base
    }
    val quiet = quietEnabled && kind != ScheduleKind.ONCE.name
    val catchUp = when (policy) {
        LatePolicy.WINDOW -> window.toIntOrNull()?.takeIf { it in MIN_CATCH_UP_MINUTES..MAX_CATCH_UP_MINUTES } ?: -1
        LatePolicy.SKIP -> 0
        LatePolicy.UNLIMITED -> null
    }
    val schedule = remember(kind, zone, time, date, weekdays, interval, cron, quiet, quietStart, quietEnd, catchUp, exact) {
        scheduleFromFields(kind, zone, time, date, weekdays, interval, cron,
            quietStart.takeIf { quiet }, quietEnd.takeIf { quiet }, catchUp)?.copy(exactWakeup = exact)
    }
    val currentEventKind = remember(eventKind) {
        runCatching { EventTriggerKind.valueOf(eventKind) }.getOrDefault(EventTriggerKind.CHARGING)
    }
    val currentEventEdge = remember(currentEventKind, eventEdge) {
        runCatching { TriggerEdge.valueOf(eventEdge) }.getOrNull()
            ?.takeIf { it in currentEventKind.allowedEdges() } ?: currentEventKind.defaultEdge()
    }
    val builtTrigger = remember(eventKind, eventEdge, eventBattery, eventTransport, eventPackage, eventText, eventCooldown, eventMaxTriggers) {
        eventTriggerFromFields(eventKind, eventEdge, eventBattery, eventTransport, eventPackage, eventText, eventCooldown, eventMaxTriggers)
    }
    val eventSchedule = remember(zone, quietEnabled, quietStart, quietEnd) {
        eventScheduleFromFields(zone, quietStart.takeIf { quietEnabled }, quietEnd.takeIf { quietEnabled })
    }
    val previews = remember(schedule) { schedule?.preview(includeZone = false).orEmpty() }
    val nextPreview = previews.firstOrNull()
    val defaultModel = models.firstOrNull { it.first == catalog.bindings.activeChatModelRef }
    val selected = if (followDefault) defaultModel else models.firstOrNull {
        it.first.providerId == provider && it.first.modelId == model
    }
    val levels = remember(catalog, selected) { if (selected == null) emptyList() else catalog.reasoningChoices(selected.first) }
    val currentEffort = if (effort == null || effort in levels) effort else QuickModelChoice.CONFIGURED
    SettingsPage(strings.get(if (task == null) R.string.automation_add else R.string.automation_edit), back, canGoBack = !busy) {
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ThetaTextField(name, { name = it.take(120) }, label = { Text(strings.get(R.string.automation_name)) }, modifier = Modifier.fillMaxWidth().testTag(AutomationUiKeys.NAME), enabled = !busy)
                ThetaTextField(prompt, { prompt = it.take(32_000) }, label = { Text(strings.get(R.string.automation_prompt)) }, modifier = Modifier.fillMaxWidth().testTag(AutomationUiKeys.PROMPT), minLines = 3, enabled = !busy)
                ThetaSegmentedTabs(
                    labels = listOf(strings.get(R.string.task_trigger_mode_schedule), strings.get(R.string.task_trigger_mode_event)),
                    selectedIndex = if (eventMode) 1 else 0,
                    onSelect = { eventMode = it == 1 },
                    enabled = !busy,
                    compact = true,
                    contentPadding = PaddingValues(0.dp),
                )
                SettingsTabBody(eventMode) {
                    if (eventMode) {
                        AutomationChoice(
                            strings.get(R.string.task_event_kind),
                            currentEventKind.name,
                            EventTriggerKind.entries.map { it.name to strings.get(it.titleRes()) },
                            !busy,
                        ) { picked ->
                            eventKind = picked
                            val nextKind = runCatching { EventTriggerKind.valueOf(picked) }.getOrDefault(EventTriggerKind.CHARGING)
                            eventEdge = nextKind.defaultEdge().name
                        }
                        val allowedEdges = currentEventKind.allowedEdges().toList()
                        if (allowedEdges.size > 1) {
                            AutomationChoice(
                                strings.get(R.string.task_event_condition),
                                currentEventEdge.name,
                                allowedEdges.map { it.name to strings.get(it.titleRes(currentEventKind)) },
                                !busy,
                            ) { eventEdge = it }
                        }
                        when (currentEventKind) {
                            EventTriggerKind.BATTERY_LEVEL -> {
                                ThetaTextField(
                                    eventBattery,
                                    { eventBattery = it.take(3) },
                                    Modifier.fillMaxWidth().testTag(AutomationUiKeys.EVENT_BATTERY),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    enabled = !busy,
                                    label = { Text(strings.get(R.string.task_event_battery_percent)) },
                                )
                                SettingsHintText(strings.get(R.string.task_event_battery_hint))
                            }
                            EventTriggerKind.NETWORK -> {
                                AutomationChoice(
                                    strings.get(R.string.task_event_network_type),
                                    eventTransport,
                                    NetworkTransportFilter.entries.map { it.name to strings.get(it.titleRes()) },
                                    !busy,
                                ) { eventTransport = it }
                            }
                            EventTriggerKind.BLUETOOTH -> {
                                ThetaTextField(
                                    eventText,
                                    { eventText = it.take(200) },
                                    Modifier.fillMaxWidth().testTag(AutomationUiKeys.EVENT_TEXT),
                                    singleLine = true,
                                    enabled = !busy,
                                    label = { Text(strings.get(R.string.task_event_device_filter)) },
                                )
                                SettingsHintText(strings.get(R.string.task_event_device_hint))
                            }
                            EventTriggerKind.NOTIFICATION -> {
                                ThetaTextField(
                                    eventPackage,
                                    { eventPackage = it.take(512) },
                                    Modifier.fillMaxWidth().testTag(AutomationUiKeys.EVENT_PACKAGE),
                                    singleLine = true,
                                    enabled = !busy,
                                    label = { Text(strings.get(R.string.task_event_package_filter_optional)) },
                                )
                                SettingsHintText(strings.get(R.string.task_event_package_hint_optional))
                                ThetaTextField(
                                    eventText,
                                    { eventText = it.take(200) },
                                    Modifier.fillMaxWidth().testTag(AutomationUiKeys.EVENT_TEXT),
                                    singleLine = true,
                                    enabled = !busy,
                                    label = { Text(strings.get(R.string.task_event_text_filter)) },
                                )
                                SettingsHintText(strings.get(R.string.task_event_text_hint_notification))
                            }
                            EventTriggerKind.FOREGROUND_APP -> {
                                ThetaTextField(
                                    eventPackage,
                                    { eventPackage = it.take(512) },
                                    Modifier.fillMaxWidth().testTag(AutomationUiKeys.EVENT_PACKAGE),
                                    singleLine = true,
                                    enabled = !busy,
                                    label = { Text(strings.get(R.string.task_event_package_filter)) },
                                )
                                SettingsHintText(strings.get(R.string.task_event_package_hint_required))
                            }
                            EventTriggerKind.SHARED_CONTENT -> {
                                ThetaTextField(
                                    eventPackage,
                                    { eventPackage = it.take(512) },
                                    Modifier.fillMaxWidth().testTag(AutomationUiKeys.EVENT_PACKAGE),
                                    singleLine = true,
                                    enabled = !busy,
                                    label = { Text(strings.get(R.string.task_event_share_source_filter)) },
                                )
                                SettingsHintText(strings.get(R.string.task_event_share_source_hint))
                                ThetaTextField(
                                    eventText,
                                    { eventText = it.take(200) },
                                    Modifier.fillMaxWidth().testTag(AutomationUiKeys.EVENT_TEXT),
                                    singleLine = true,
                                    enabled = !busy,
                                    label = { Text(strings.get(R.string.task_event_text_filter)) },
                                )
                                SettingsHintText(strings.get(R.string.task_event_text_hint_share))
                            }
                            EventTriggerKind.CHARGING -> Unit
                        }
                        ThetaTextField(
                            eventCooldown,
                            { eventCooldown = it.take(4) },
                            Modifier.fillMaxWidth().testTag(AutomationUiKeys.EVENT_COOLDOWN),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            enabled = !busy,
                            label = { Text(strings.get(R.string.task_event_cooldown)) },
                        )
                        SettingsHintText(strings.get(R.string.task_event_cooldown_hint))
                        ThetaTextField(
                            eventMaxTriggers,
                            { eventMaxTriggers = it.take(5) },
                            Modifier.fillMaxWidth().testTag(AutomationUiKeys.EVENT_MAX_TRIGGERS),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            enabled = !busy,
                            label = { Text(strings.get(R.string.task_event_max_triggers)) },
                        )
                        SettingsHintText(strings.get(R.string.task_event_max_triggers_hint))
                    } else {
                        AutomationChoice(strings.get(R.string.automation_schedule), kind, ScheduleKind.entries.map { it.name to strings.get(when (it) {
                            ScheduleKind.ONCE -> R.string.automation_once
                            ScheduleKind.DAILY -> R.string.automation_daily
                            ScheduleKind.WEEKLY -> R.string.automation_weekly
                            ScheduleKind.INTERVAL -> R.string.task_center_interval
                            ScheduleKind.CRON -> R.string.task_center_cron
                        }) }, !busy) { kind = it }
                        when (kind) {
                            ScheduleKind.CRON.name -> {
                                ThetaTextField(cron, { cron = it },
                                    Modifier.fillMaxWidth().testTag(AutomationUiKeys.CRON), singleLine = true,
                                    enabled = !busy, label = { Text(strings.get(R.string.task_center_cron_label)) })
                                SettingsHintText(strings.get(R.string.task_center_cron_hint, WEEKDAY_CRON))
                            }
                            ScheduleKind.INTERVAL.name -> {
                                ThetaTextField(interval, { interval = it }, Modifier.fillMaxWidth().testTag(AutomationUiKeys.INTERVAL),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true, enabled = !busy, label = { Text(strings.get(R.string.task_center_minutes)) })
                                SettingsHintText(strings.get(R.string.task_center_interval_hint, MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES))
                            }
                            else -> AutomationSelector(strings.get(R.string.automation_pick_time), time, !busy) { timeField = R.string.automation_pick_time }
                        }
                        if (kind == ScheduleKind.ONCE.name) {
                            AutomationSelector(strings.get(R.string.automation_pick_date), date, !busy) { showDatePicker = true }
                        }
                        if (kind == ScheduleKind.WEEKLY.name) {
                            Text(strings.get(R.string.automation_weekday), style = MaterialTheme.typography.bodyLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                automationWeekdays.forEachIndexed { index, label ->
                                    val day = index + 1
                                    ThetaFilterChip(day in weekdays, {
                                        weekdays = if (day in weekdays) weekdays - day else weekdays + day
                                    }, strings.get(label), enabled = !busy)
                                }
                            }
                        }
                    }
                    val selectedZoneChoice = if (customZoneMode) CUSTOM_TIME_ZONE_KEY else zone
                    AutomationChoice(strings.get(R.string.automation_pick_zone), selectedZoneChoice, zoneChoices, !busy) { picked ->
                        if (picked == CUSTOM_TIME_ZONE_KEY) {
                            customZoneMode = true
                        } else {
                            customZoneMode = false
                            zone = picked
                        }
                    }
                    if (customZoneMode) {
                        ThetaTextField(zone, { zone = it }, label = { Text(strings.get(R.string.automation_zone)) }, modifier = Modifier.fillMaxWidth(), enabled = !busy, singleLine = true)
                    }
                }
            }
        }
        if (eventMode) {
            TaskEventPermissionCard(currentEventKind)
            SettingsCard {
                SettingsSwitchRow(
                    strings.get(R.string.task_timing_quiet),
                    quietEnabled,
                    { quietEnabled = it },
                    subtitle = strings.get(R.string.task_event_quiet_help),
                    enabled = !busy,
                )
                if (quietEnabled) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 8.dp)) {
                        AutomationSelector(strings.get(R.string.task_timing_from), quietStart, !busy) { timeField = R.string.task_timing_from }
                        AutomationSelector(strings.get(R.string.task_timing_until), quietEnd, !busy) { timeField = R.string.task_timing_until }
                    }
                }
            }
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val previewLabel = if (eventSchedule != null) builtTrigger?.label(strings, includeCooldown = true) else null
                    Text(
                        if (previewLabel != null) strings.get(R.string.task_event_preview, previewLabel)
                        else strings.get(when {
                            currentEventKind == EventTriggerKind.BATTERY_LEVEL && eventBattery.trim().toIntOrNull() !in 1..100 ->
                                R.string.task_event_invalid_battery
                            currentEventKind == EventTriggerKind.FOREGROUND_APP && eventPackage.none { it != ',' && it != ';' && !it.isWhitespace() } ->
                                R.string.task_event_invalid_package
                            eventCooldown.trim().toIntOrNull() !in 0..MAX_TRIGGER_COOLDOWN_MINUTES ->
                                R.string.task_event_invalid_cooldown
                            eventMaxTriggers.trim().isNotEmpty() && eventMaxTriggers.trim().toIntOrNull() !in 1..MAX_EVENT_TRIGGERS_CAP ->
                                R.string.task_event_invalid_max_triggers
                            quietEnabled && quietStart == quietEnd ->
                                R.string.task_timing_invalid_range
                            else -> R.string.automation_next_preview_invalid
                        }),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (previewLabel != null) colors.primary else colors.error,
                    )
                    Text(
                        strings.get(R.string.task_event_preview_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        } else {
            TaskAlarmOptions(exact, !busy) { exact = it }
            SettingsCard {
                if (kind != ScheduleKind.ONCE.name) SettingsSwitchRow(strings.get(R.string.task_timing_quiet), quiet,
                    { quietEnabled = it }, subtitle = strings.get(R.string.task_timing_quiet_help), enabled = !busy)
                Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 8.dp)) {
                    if (quiet) {
                        AutomationSelector(strings.get(R.string.task_timing_from), quietStart, !busy) { timeField = R.string.task_timing_from }
                        AutomationSelector(strings.get(R.string.task_timing_until), quietEnd, !busy) { timeField = R.string.task_timing_until }
                    }
                    AutomationChoice(strings.get(R.string.task_timing_delay), policy.name,
                        LatePolicy.entries.map { it.name to strings.get(it.label) }, !busy) { policy = LatePolicy.valueOf(it) }
                    if (policy == LatePolicy.WINDOW) {
                        ThetaTextField(window, { window = it }, Modifier.fillMaxWidth().testTag(AutomationUiKeys.WINDOW),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                            enabled = !busy, label = { Text(strings.get(R.string.task_timing_minutes)) })
                    } else if (policy == LatePolicy.SKIP) SettingsHintText(strings.get(R.string.task_timing_tolerance))
                }
            }
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (nextPreview != null) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            itemVerticalAlignment = Alignment.CenterVertically) {
                            Text(strings.get(R.string.automation_next_preview), Modifier.padding(end = 12.dp),
                                style = MaterialTheme.typography.titleSmall)
                            Text(zone.trim(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        previews.forEachIndexed { index, time ->
                            Text(time, style = MaterialTheme.typography.bodyMedium.tabularNums(),
                                color = if (index == 0) colors.primary else colors.onSurface)
                        }
                    } else Text(
                        strings.get(when {
                            catchUp == -1 -> R.string.task_timing_invalid_window
                            quiet && quietStart == quietEnd -> R.string.task_timing_invalid_range
                            quiet && schedule != null -> R.string.task_timing_no_slot
                            kind == ScheduleKind.CRON.name && runCatching { ZoneId.of(zone.trim()) }.isSuccess -> R.string.task_center_invalid_cron
                            kind == ScheduleKind.INTERVAL.name && interval.toIntOrNull() !in MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES -> R.string.task_center_invalid_interval
                            kind == ScheduleKind.WEEKLY.name && weekdays.isEmpty() -> R.string.task_center_invalid_days
                            else -> R.string.automation_next_preview_invalid
                        }),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.error,
                    )
                    Text(
                        strings.get(R.string.automation_delay_short),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    val hyper = LocalThetaThemeTokens.current.hyper
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .thetaPress(true, dstSource)
                            .clickable(interactionSource = dstSource, indication = if (hyper) null else androidx.compose.material3.ripple()) { dstExpanded = !dstExpanded }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            strings.get(R.string.automation_dst_toggle),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.primary,
                        )
                        ThetaExpandChevron(dstExpanded)
                    }
                    ThetaExpandable(dstExpanded) {
                        Text(
                            strings.get(when (kind) {
                                ScheduleKind.INTERVAL.name -> R.string.task_center_interval_timing
                                ScheduleKind.CRON.name -> R.string.task_center_cron_timing
                                else -> R.string.automation_timing
                            }),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (!loaded && !loadFailed) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (loadFailed) Text(strings.get(R.string.automation_storage_error), color = MaterialTheme.colorScheme.error)
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val display = selected?.second ?: strings.get(R.string.automation_select)
                AutomationSelector(strings.get(R.string.automation_model), if (followDefault) strings.get(R.string.task_route_follow) else display,
                    !busy && models.isNotEmpty()) { modelSheet = true }
                if (followDefault && selected != null) SettingsHintText(strings.get(R.string.task_route_current, display))
                if (loaded && (provider != null || followDefault) && selected == null) Text(strings.get(R.string.task_center_missing_model), color = colors.error)
            }
            if (levels.isNotEmpty()) {
                SettingsCardDivider()
                SettingsOptions(strings.get(R.string.subagents_reasoning), listOf(QuickModelChoice.CONFIGURED, null) + levels,
                    currentEffort, !busy, { strings.taskEffort(it) }) { effort = it }
            }
            SettingsCardDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 4.dp)) {
                val choices = listOf(String() to strings.get(R.string.automation_no_persona)) +
                    personas.mapNotNull { (id, label) -> id?.let { it to label } }
                if (choices.size <= 6) AutomationChoice(strings.get(R.string.automation_persona), persona.orEmpty(),
                    choices, !busy) { persona = it.ifBlank { null } }
                else AutomationSelector(strings.get(R.string.automation_persona),
                    choices.firstOrNull { it.first == persona.orEmpty() }?.second ?: strings.get(R.string.automation_select), !busy) {
                    personaSheet = true
                }
            }
            SettingsCardDivider()
            SettingsLink(strings.get(R.string.task_tools_title), toolScope.summary(strings), enabled = !busy) { toolsOpen = true }
        }
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(strings.get(R.string.task_section_organization), style = MaterialTheme.typography.titleSmall, color = colors.primary)
                val selectedGroup = groups.firstOrNull { it.id == groupId }
                val groupChoices = listOf(String() to strings.get(R.string.task_group_default)) + groups.map { it.id to it.name }
                if (groupChoices.size <= 6) {
                    AutomationChoice(strings.get(R.string.task_group_label), groupId.orEmpty(), groupChoices, !busy) {
                        groupId = it.ifBlank { null }
                    }
                } else {
                    AutomationSelector(
                        strings.get(R.string.task_group_label),
                        selectedGroup?.name ?: strings.get(R.string.task_group_default),
                        !busy,
                    ) { groupSheet = true }
                }
                SettingsHintText(
                    if (selectedGroup != null) strings.get(R.string.task_group_hint_bound, selectedGroup.name)
                    else strings.get(R.string.task_group_hint_default),
                )
            }
            SettingsCardDivider()
            SettingsSwitchRow(strings.get(R.string.task_archive_channel), channel, { channel = it }, enabled = !busy,
                subtitle = strings.get(if (channel) R.string.task_archive_channel_on else R.string.task_archive_channel_off))
            SettingsCardDivider()
            SettingsSwitchRow(strings.get(R.string.task_reuse_session), reuseSession, { reuseSession = it }, enabled = !busy,
                subtitle = strings.get(if (reuseSession) R.string.task_reuse_session_on else R.string.task_reuse_session_off))
            if (!reuseSession) {
                SettingsCardDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 8.dp)) {
                    val retentionChoices = TASK_RETENTION_CHOICES.map { count ->
                        count.toString() to if (count == 0) strings.get(R.string.task_retention_unlimited)
                        else strings.get(R.string.task_retention_count, count)
                    }
                    AutomationChoice(strings.get(R.string.task_retention_label), retentionLimit.toString(), retentionChoices, !busy) {
                        retentionLimit = it.toIntOrNull() ?: DEFAULT_TASK_RETENTION
                    }
                    SettingsHintText(strings.get(R.string.task_retention_hint))
                }
                if (delivery == TaskDelivery.IMPORTANT || delivery == TaskDelivery.CHANGED) {
                    SettingsCardDivider()
                    SettingsSwitchRow(strings.get(R.string.task_skip_unchanged), skipUnchanged, { skipUnchanged = it },
                        enabled = !busy, subtitle = strings.get(R.string.task_skip_unchanged_hint))
                }
            }
        }
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 8.dp)) {
                AutomationChoice(strings.get(R.string.task_center_delivery), delivery.name,
                    TaskDelivery.entries.map { it.name to strings.get(it.title) }, !busy) { delivery = TaskDelivery.valueOf(it) }
                if (delivery != TaskDelivery.ALWAYS) SettingsHintText(strings.get(when (delivery) {
                    TaskDelivery.CHANGED -> R.string.task_center_delivery_diff_hint
                    TaskDelivery.IMPORTANT -> R.string.task_notebook_important_hint
                    TaskDelivery.REVIEW -> R.string.task_center_delivery_review_hint
                    else -> R.string.task_center_delivery_silent_hint
                }))
            }
        }
        if (loaded && models.isEmpty()) Text(strings.get(R.string.automation_no_models))
        if (invalid) Text(strings.get(R.string.automation_invalid), color = MaterialTheme.colorScheme.error)
        error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
        val available = selected != null
        val canSchedule = if (eventMode) builtTrigger != null && eventSchedule != null
            else nextPreview != null || (task?.enabled == false && schedule?.kind == ScheduleKind.ONCE)
        ThetaPrimaryButton(enabled = !busy && loaded && available && canSchedule, onClick = {
            try {
                val ref = requireNotNull(selected).first
                require(models.any { it.first == ref } && (persona == null || personas.any { it.first == persona }))
                val saved = if (eventMode) {
                    val finalSchedule = requireNotNull(eventSchedule)
                    val finalTrigger = requireNotNull(builtTrigger)
                    if (task == null) ScheduledTask(name = name.trim(), prompt = prompt.trim(), schedule = finalSchedule, model = ref, personaId = persona, trigger = finalTrigger)
                    else task.copy(name = name.trim(), prompt = prompt.trim(), schedule = finalSchedule, model = ref, personaId = persona, trigger = finalTrigger)
                } else {
                    requireNotNull(schedule)
                    val next = schedule.next(Instant.now()); require(next != null || task?.enabled == false)
                    if (task == null) ScheduledTask(name = name.trim(), prompt = prompt.trim(), schedule = schedule, model = ref, personaId = persona, trigger = null)
                    else task.copy(name = name.trim(), prompt = prompt.trim(), schedule = schedule, model = ref, personaId = persona, trigger = null)
                }
                invalid = false
                save(saved.copy(delivery = delivery, followDefault = followDefault, reasoning = currentEffort,
                    toolScope = toolScope, channel = channel, groupId = groupId, reuseSession = reuseSession,
                    retentionLimit = retentionLimit, skipUnchangedArchive = skipUnchanged))
            } catch (_: Exception) { invalid = true }
        }, modifier = Modifier.fillMaxWidth().testTag(AutomationUiKeys.SAVE)) { Text(strings.get(R.string.automation_save)) }
    }
    if (toolsOpen) TaskToolSheet(toolScope, { toolsOpen = false }) {
        toolNames = it.encoded()
        toolsOpen = false
    }
    if (modelSheet) {
        val current = selected?.first?.takeUnless { followDefault }
        fun pick(ref: ModelRef, follow: Boolean) {
            val choice = QuickModelChoice(current, currentEffort).select(ref, catalog)
            effort = choice.effort
            followDefault = follow
            provider = ref.providerId
            model = ref.modelId
            modelSheet = false
        }
        ProviderModelSheet(catalog.copy(bindings = catalog.bindings.copy(activeChatModelRef = current)),
            ModelPurpose.CHAT, enabled = !busy, busy = busy, error = null,
            groupByProvider = true, header = {
                Text(strings.get(R.string.automation_model), style = MaterialTheme.typography.titleLarge)
                SettingsRadioRow(strings.get(R.string.task_route_follow), followDefault, !busy && defaultModel != null,
                    subtitle = defaultModel?.second ?: strings.get(R.string.task_route_no_default)) {
                    defaultModel?.let { pick(it.first, true) }
                }
            }, close = { modelSheet = false }, select = { ref -> if (ref != null) pick(ref, false) })
    }
    if (personaSheet) ThetaDialog(title = strings.get(R.string.automation_persona), onDismissRequest = { personaSheet = false },
        confirmLabel = strings.get(R.string.chat_close), onConfirm = { personaSheet = false }, wide = true) {
        ChatChoiceDirectory(personas.filter { it.first != null }, { it.first.orEmpty() }, { it.second },
            R.string.chat_persona_search, R.string.chat_persona_no_match, shortcuts = {
                ChatChoiceRow(strings.get(R.string.automation_no_persona), persona == null, !busy) { persona = null; personaSheet = false }
            }) { entry ->
            ChatChoiceRow(entry.second, persona == entry.first, !busy) { persona = entry.first; personaSheet = false }
        }
    }
    if (groupSheet) ThetaDialog(title = strings.get(R.string.task_group_label), onDismissRequest = { groupSheet = false },
        confirmLabel = strings.get(R.string.chat_close), onConfirm = { groupSheet = false }, wide = true) {
        ChatChoiceDirectory(groups, { it.id }, { it.name },
            R.string.group_search, R.string.group_no_match, shortcuts = {
                ChatChoiceRow(strings.get(R.string.task_group_default), groupId == null, !busy) { groupId = null; groupSheet = false }
            }) { entry ->
            ChatChoiceRow(entry.name, groupId == entry.id, !busy) { groupId = entry.id; groupSheet = false }
        }
    }
    timeField?.let { field ->
        val (initHour, initMinute) = parseHourMinute(when (field) {
            R.string.task_timing_from -> quietStart
            R.string.task_timing_until -> quietEnd
            else -> time
        })
        val pickerState = rememberTimePickerState(initialHour = initHour, initialMinute = initMinute, is24Hour = true)
        ThetaDialog(
            title = strings.get(field),
            onDismissRequest = { timeField = null },
            confirmLabel = strings.get(R.string.web_confirm),
            onConfirm = {
                val value = formatHourMinute(pickerState.hour, pickerState.minute)
                when (field) {
                    R.string.task_timing_from -> quietStart = value
                    R.string.task_timing_until -> quietEnd = value
                    else -> time = value
                }
                timeField = null
            },
            dismissLabel = strings.get(R.string.cancel),
            onDismiss = { timeField = null },
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                if (tokens.hyper) TimeInput(state = pickerState) else TimePicker(state = pickerState)
            }
        }
    }
    if (showDatePicker) {
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = parseDateUtcMillis(date))
        if (tokens.hyper) ThetaDialog(
            title = strings.get(R.string.automation_pick_date),
            wide = true,
            onDismissRequest = { showDatePicker = false },
            confirmLabel = strings.get(R.string.web_confirm),
            onConfirm = {
                pickerState.selectedDateMillis?.let { date = formatDateFromUtcMillis(it) }
                showDatePicker = false
            },
            dismissLabel = strings.get(R.string.cancel),
            onDismiss = { showDatePicker = false },
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                DatePicker(state = pickerState, title = null, headline = null, showModeToggle = false)
            }
        } else ThetaPageWindow {
            DatePickerDialog(
                onDismissRequest = { showDatePicker = false },
                confirmButton = {
                    ThetaTextButton(onClick = {
                        pickerState.selectedDateMillis?.let { date = formatDateFromUtcMillis(it) }
                        showDatePicker = false
                    }) { Text(strings.get(R.string.web_confirm)) }
                },
                dismissButton = {
                    ThetaTextButton(onClick = { showDatePicker = false }) { Text(strings.get(R.string.cancel)) }
                },
            ) {
                DatePicker(state = pickerState)
            }
        }
    }
}

@Composable
private fun AutomationChoice(label: String, selected: String, choices: List<Pair<String, String>>, enabled: Boolean,
    select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AutomationSelector(label, choices.firstOrNull { it.first == selected }?.second ?: uiStrings().get(R.string.automation_select),
            enabled && choices.isNotEmpty()) { expanded = true }
        ThetaDropdownMenu(expanded, { expanded = false }) { choices.forEach { (id, name) ->
            ThetaMenuItem(text = { Text(name) }, onClick = { select(id); expanded = false })
        } }
    }
}

@Composable
private fun AutomationSelector(label: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, onClick = onClick)
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        ThetaRowArrow()
    }
}
