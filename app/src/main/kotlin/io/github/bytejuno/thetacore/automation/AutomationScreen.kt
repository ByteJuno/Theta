package io.github.bytejuno.thetacore.automation

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.settings.AddAction
import io.github.bytejuno.thetacore.settings.ItemMenu
import io.github.bytejuno.thetacore.settings.ItemAction
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import androidx.compose.foundation.clickable
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.settings.SettingsLink
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.provider.ModelRef
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.uiStrings
import java.time.*
import kotlinx.coroutines.*

@Composable
internal fun AutomationScreen(
    host: ThetaApplication,
    back: () -> Unit,
    onOpenApproval: (() -> Unit)? = null,
) {
    val runtime = host.automation
    val strings = uiStrings()
    val scope = rememberCoroutineScope()
    val approval by host.approvalSettings.state.collectAsState()
    LaunchedEffect(host.approvalSettings) {
        withContext(Dispatchers.IO) { runCatching { host.approvalSettings.ensureLoaded() } }
    }
    var book by remember { mutableStateOf<TaskBook?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<ScheduledTask?>(null) }
    var feedback by remember { mutableStateOf<Int?>(null) }
    var notifications by remember { mutableStateOf(host.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifications = it }
    LaunchedEffect(runtime) {
        try {
            runtime.tasks.initialize()
            runtime.tasks.store.data.collect { book = it }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = R.string.automation_storage_error }
    }
    fun mutate(action: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null; feedback = null
        scope.launch {
            try { withContext(Dispatchers.IO) { action() }; editing = false; deleting = null; feedback = R.string.automation_saved }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: IllegalArgumentException) { error = R.string.automation_invalid }
            catch (_: Exception) { error = R.string.automation_storage_error }
            finally { busy = false }
        }
    }
    if (editing) {
        AutomationEditor(
            loadChoices = { loadAutomationChoices(host) },
            task = book?.tasks?.firstOrNull { it.id == editId },
            busy = busy,
            error = error,
            back = { if (!busy) { editing = false; error = null } },
            save = { task -> mutate { runtime.tasks.save(task) } },
            approvalMode = approval.mode,
            onOpenApproval = onOpenApproval,
        )
        return
    }
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val canAdd = !busy && book?.tasks?.size?.let { it < 100 } == true
    fun startAdd() { editId = null; editing = true }
    SettingsPage(strings.get(R.string.automation_title), back, headerAction = {
        if (book?.tasks?.isNotEmpty() == true) AddAction(R.string.automation_add, canAdd, ::startAdd)
    }) {
        io.github.bytejuno.thetacore.settings.SettingsHintText(strings.get(R.string.automation_explanation))
        AutomationEffectivePolicyCard(approval.mode, onOpenApproval)
        if (!notifications) {
            SettingsCard {
                Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(strings.get(R.string.automation_notification_off), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    ThetaSecondaryButton(onClick = { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                        Text(strings.get(R.string.automation_notifications))
                    }
                }
            }
        }
        error?.let {
            SettingsCard {
                Text(strings.get(it), Modifier.fillMaxWidth().padding(tokens.pageInset), color = colors.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        feedback?.let {
            Text(strings.get(it), Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodySmall, color = colors.primary)
        }
        val current = book
        if (current == null) { if (error == null) ThetaLinearProgress(Modifier.fillMaxWidth()) }
        else {
            if (current.recovered) {
                SettingsCard {
                    Text(strings.get(R.string.automation_recovered), Modifier.fillMaxWidth().padding(tokens.pageInset),
                        color = colors.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (current.tasks.isEmpty()) {
                SettingsEmptyStateCard(
                    icon = R.drawable.ic_settings_automation,
                    title = strings.get(R.string.settings_automation_empty_title),
                    message = strings.get(R.string.settings_automation_empty_hint),
                    actionLabel = strings.get(R.string.automation_add),
                    actionEnabled = canAdd,
                    onAction = ::startAdd,
                )
            }
            current.tasks.sortedBy { it.name }.forEach { task ->
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(task.name, style = MaterialTheme.typography.titleMedium)
                                if (task.enabled) task.nextAt?.let {
                                    Text(strings.get(R.string.automation_next, formattedInstant(it, task.schedule.zone)),
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                                SettingsStatusBadge(strings.get(scheduledStatusLabel(task.status)), positive = task.enabled)
                            }
                            ItemMenu(strings.get(R.string.item_actions, task.name), listOf(
                                ItemAction(R.string.automation_edit, !busy && task.activeToken == null) { editId = task.id; editing = true },
                                ItemAction(R.string.automation_trial, !busy && task.activeToken == null) { mutate { runtime.tasks.trial(task.id) } },
                                ItemAction(R.string.automation_delete, !busy) { deleting = task },
                            ))
                        }
                        task.lastAt?.let {
                            Text(strings.get(R.string.automation_last, formattedInstant(it, task.schedule.zone)),
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                        if (task.summary.isNotBlank()) Text(task.summary, style = MaterialTheme.typography.bodySmall)

                        task.sessionId?.let { session ->
                            TextButton(onClick = { host.startActivity(automationSessionIntent(host, session).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                                Text(strings.get(R.string.automation_result))
                            }
                        }
                    }
                    SettingsCardDivider(insetStart = 0.dp)
                    SettingsSwitchRow(strings.get(R.string.automation_enabled), task.enabled,
                        enabled = !busy, onCheckedChange = { enabled -> mutate { runtime.tasks.enable(task.id, enabled) } })
                }
            }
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
            onConfirm = { mutate { runtime.tasks.delete(task.id) } },
            onDismiss = { if (!busy) deleting = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AutomationEditor(
    loadChoices: suspend () -> AutomationChoices,
    task: ScheduledTask?,
    busy: Boolean,
    error: Int?,
    back: () -> Unit,
    save: (ScheduledTask) -> Unit,
    approvalMode: ApprovalMode = ApprovalMode.FULL_AUTO,
    onOpenApproval: (() -> Unit)? = null,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val deviceZone = remember { ZoneId.systemDefault().id }
    var name by rememberSaveable { mutableStateOf(task?.name.orEmpty()) }
    var prompt by rememberSaveable { mutableStateOf(task?.prompt.orEmpty()) }
    var kind by rememberSaveable { mutableStateOf(task?.schedule?.kind?.name ?: ScheduleKind.DAILY.name) }
    var time by rememberSaveable { mutableStateOf(task?.schedule?.time ?: LocalTime.of(9, 0).toString()) }
    var date by rememberSaveable { mutableStateOf(task?.schedule?.date ?: LocalDate.now().plusDays(1).toString()) }
    var zone by rememberSaveable { mutableStateOf(task?.schedule?.zone ?: deviceZone) }
    var customZoneMode by rememberSaveable {
        mutableStateOf(zone != deviceZone && zone !in COMMON_TIME_ZONES)
    }
    var weekday by rememberSaveable { mutableIntStateOf(task?.schedule?.weekday ?: 1) }
    var provider by rememberSaveable { mutableStateOf(task?.model?.providerId) }
    var model by rememberSaveable { mutableStateOf(task?.model?.modelId) }
    var persona by rememberSaveable { mutableStateOf(task?.personaId) }
    var models by remember { mutableStateOf<List<Pair<ModelRef, String>>>(emptyList()) }
    var personas by remember { mutableStateOf<List<Pair<String?, String>>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var dstExpanded by rememberSaveable { mutableStateOf(false) }
    val dstSource = remember { MutableInteractionSource() }
    LaunchedEffect(Unit) {
        try {
            val choices = loadChoices()
            val catalog = choices.catalog
            models = catalog.providers.flatMap { p -> p.models.filter { it.chat }.map {
                ModelRef(p.connection.providerId, it.modelId) to strings.get(R.string.automation_model_label, p.connection.displayName, it.label)
            } }
            personas = choices.personas
            if (provider == null) { provider = catalog.bindings.activeChatModelRef?.providerId; model = catalog.bindings.activeChatModelRef?.modelId }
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
    val nextPreview = remember(kind, zone, time, date, weekday) {
        previewNextRunLabel(kind, zone, time, date, weekday)
    }
    SettingsPage(strings.get(if (task == null) R.string.automation_add else R.string.automation_edit), back, canGoBack = !busy) {
        AutomationEffectivePolicyCard(approvalMode, onOpenApproval)
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ThetaTextField(name, { name = it.take(120) }, label = { Text(strings.get(R.string.automation_name)) }, modifier = Modifier.fillMaxWidth().testTag(AutomationUiKeys.NAME), enabled = !busy)
                ThetaTextField(prompt, { prompt = it.take(32_000) }, label = { Text(strings.get(R.string.automation_prompt)) }, modifier = Modifier.fillMaxWidth().testTag(AutomationUiKeys.PROMPT), minLines = 3, enabled = !busy)
                AutomationChoice(strings.get(R.string.automation_schedule), kind, ScheduleKind.entries.map { it.name to strings.get(when (it) {
                    ScheduleKind.ONCE -> R.string.automation_once
                    ScheduleKind.DAILY -> R.string.automation_daily
                    ScheduleKind.WEEKLY -> R.string.automation_weekly
                }) }, !busy) { kind = it }
                AutomationSelector(strings.get(R.string.automation_pick_time), time, !busy) { showTimePicker = true }
                if (kind == ScheduleKind.ONCE.name) {
                    AutomationSelector(strings.get(R.string.automation_pick_date), date, !busy) { showDatePicker = true }
                }
                if (kind == ScheduleKind.WEEKLY.name) AutomationChoice(strings.get(R.string.automation_weekday), weekday.toString(),
                    automationWeekdays.mapIndexed { i, label -> (i + 1).toString() to strings.get(label) }, !busy) { weekday = it.toInt() }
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
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (nextPreview != null) strings.get(R.string.automation_next_preview, nextPreview)
                    else strings.get(R.string.automation_next_preview_invalid),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (nextPreview != null) colors.primary else colors.error,
                )
                Text(
                    strings.get(R.string.automation_delay_short),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).hyperPressScale(true, dstSource)
                        .clickable(interactionSource = dstSource, indication = if (tokens.hyper) null else LocalIndication.current) { dstExpanded = !dstExpanded }.padding(vertical = 4.dp),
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
                        strings.get(R.string.automation_timing),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (!loaded && !loadFailed) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (loadFailed) Text(strings.get(R.string.automation_storage_error), color = MaterialTheme.colorScheme.error)
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val selectedModel = models.indexOfFirst { it.first == ModelRef(provider.orEmpty(), model.orEmpty()) }.toString()
                AutomationChoice(strings.get(R.string.automation_model), selectedModel, models.mapIndexed { i, p -> i.toString() to p.second }, !busy) {
                    val ref = models[it.toInt()].first; provider = ref.providerId; model = ref.modelId
                }
                AutomationChoice(strings.get(R.string.automation_persona), persona.orEmpty(),
                    listOf("" to strings.get(R.string.automation_no_persona)) + personas.map { it.first.orEmpty() to it.second }, !busy) { persona = it.ifBlank { null } }
            }
        }
        if (loaded && models.isEmpty()) Text(strings.get(R.string.automation_no_models))
        if (invalid) Text(strings.get(R.string.automation_invalid), color = MaterialTheme.colorScheme.error)
        error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
        ThetaPrimaryButton(enabled = !busy && loaded && models.isNotEmpty(), onClick = {
            try {
                val ref = ModelRef(requireNotNull(provider), requireNotNull(model))
                require(models.any { it.first == ref } && (persona == null || personas.any { it.first == persona }))
                val schedule = TaskSchedule(ScheduleKind.valueOf(kind), zone.trim(), LocalTime.parse(time.trim()).toString(), date.trim(), weekday)
                val next = schedule.next(Instant.now()); require(next != null || task?.enabled == false)
                val saved = if (task == null) ScheduledTask(name = name.trim(), prompt = prompt.trim(), schedule = schedule, model = ref, personaId = persona)
                    else task.copy(name = name.trim(), prompt = prompt.trim(), schedule = schedule, model = ref, personaId = persona)
                invalid = false; save(saved)
            } catch (_: Exception) { invalid = true }
        }, modifier = Modifier.fillMaxWidth().testTag(AutomationUiKeys.SAVE)) { Text(strings.get(R.string.automation_save)) }
    }
    if (showTimePicker) {
        val (initHour, initMinute) = parseHourMinute(time)
        val pickerState = rememberTimePickerState(initialHour = initHour, initialMinute = initMinute, is24Hour = true)
        ThetaDialog(
            title = strings.get(R.string.automation_pick_time),
            onDismissRequest = { showTimePicker = false },
            confirmLabel = strings.get(R.string.web_confirm),
            onConfirm = {
                time = formatHourMinute(pickerState.hour, pickerState.minute)
                showTimePicker = false
            },
            dismissLabel = strings.get(R.string.cancel),
            onDismiss = { showTimePicker = false },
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
                    TextButton(onClick = {
                        pickerState.selectedDateMillis?.let { date = formatDateFromUtcMillis(it) }
                        showDatePicker = false
                    }) { Text(strings.get(R.string.web_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { showDatePicker = false }) { Text(strings.get(R.string.cancel)) }
                },
            ) {
                DatePicker(state = pickerState)
            }
        }
    }
}

@Composable
private fun AutomationEffectivePolicyCard(mode: ApprovalMode, onOpenApproval: (() -> Unit)?) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val description = when (mode) {
        ApprovalMode.FULL_AUTO -> strings.get(R.string.automation_policy_full_auto)
        ApprovalMode.BALANCED -> strings.get(R.string.automation_policy_restricted, strings.get(R.string.settings_balanced_label))
        ApprovalMode.STRICT -> strings.get(R.string.automation_policy_restricted, strings.get(R.string.chat_approval_mode_strict))
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(strings.get(R.string.automation_policy_title), style = MaterialTheme.typography.titleSmall)
            Text(description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (onOpenApproval != null) {
            SettingsCardDivider(insetStart = 0.dp)
            SettingsLink(strings.get(R.string.automation_open_approval), summary = null, onClick = onOpenApproval)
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
            DropdownMenuItem(text = { Text(name) }, onClick = { select(id); expanded = false })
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
        Icon(painterResource(R.drawable.ic_settings_chevron), null, Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
