package io.github.bytejuno.thetacore.overlay

import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import top.yukonga.miuix.kmp.squircle.squircleSurface
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.ThetaSwitch
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsStatusBadge
import io.github.bytejuno.thetacore.settings.ItemMenu
import io.github.bytejuno.thetacore.settings.ItemAction
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.settings.PermissionStatusHeading
import io.github.bytejuno.thetacore.settings.SystemSettingsButton
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.entry.QuickWorkflowPreset
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import io.github.bytejuno.thetacore.entry.WakeupPreferences
import io.github.bytejuno.thetacore.entry.WakeupDestination
import io.github.bytejuno.thetacore.settings.WakeupDestinationRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.bytejuno.thetacore.entry.QuickSystemShortcuts
import io.github.bytejuno.thetacore.entry.QuickWorkflowPresets

@Composable
internal fun FloatingProgressSettings(host: ThetaApplication, back: () -> Unit, manage: () -> Unit) {
    val runtime = host.floatingProgress
    val enabled by runtime.enabled.collectAsState()
    val permission by runtime.permission.collectAsState()
    var failed by remember { mutableStateOf(false) }
    FloatingProgressSettingsContent(enabled, permission, failed, runtime::setEnabled,
        { failed = !openFloatingPermissionSettings(host) }, back,
        shortcuts = { QuickBallSettings(host) },
        workflows = {
            val shortcuts = remember(host) { QuickSystemShortcuts(host) }
            QuickSystemSettings(shortcuts::widgetCount, shortcuts::requestWidget, shortcuts::requestTile)
            QuickWorkflows(host)
        },
        quickSettings = {
            val chat by host.chat.state.collectAsState()
            io.github.bytejuno.thetacore.settings.WithChatCatalog(host, chat.sessionId) { models, failedLoad, retry ->
                QuickModelSettings(host.quickChatModels, models, failedLoad, retry, manage)
            }
        })
}

@Composable
internal fun FloatingProgressSettingsContent(enabled: Boolean, permission: Boolean, failed: Boolean,
    setEnabled: (Boolean) -> Unit, openPermission: () -> Unit, back: () -> Unit,
    shortcuts: @Composable () -> Unit = {},
    workflows: @Composable () -> Unit = {},
    quickSettings: @Composable () -> Unit = {},
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val title = strings.get(R.string.floating_progress_title)
    val permissionCard: @Composable () -> Unit = {
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PermissionStatusHeading(strings.get(R.string.system_settings_overlay_permission),
                    strings.get(if (permission) R.string.system_settings_granted else R.string.system_settings_not_granted), permission)
                Text(
                    strings.get(if (permission) R.string.floating_progress_granted else R.string.floating_progress_fallback),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (!permission) {
                    SystemSettingsButton(strings.get(R.string.floating_progress_grant), openPermission)
                }
                if (failed && !permission) {
                    Text(
                        strings.get(R.string.floating_progress_settings_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                    )
                }
            }
        }
    }
    SettingsPage(title, back) {
        shortcuts()
        if (!permission) permissionCard()
        quickSettings()
        SettingsCard {
            SettingsSwitchRow(
                title = strings.get(R.string.system_settings_overlay_feature), checked = enabled,
                onCheckedChange = setEnabled,
                subtitle = strings.get(if (enabled) R.string.system_settings_on else R.string.system_settings_off),
            )
        }
        if (permission) permissionCard()
        workflows()
        SettingsSectionTitle(strings.get(R.string.floating_guide_title))
        SettingsCard {
            Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Use the actual capsule for the gesture guide. The preview never starts a task.
                var showControls by remember { mutableStateOf(true) }
                Box(Modifier.align(Alignment.CenterHorizontally)) {
                    AndroidView(
                        factory = { context ->
                            FloatingProgressView(context, {}, {}, {}).apply {
                                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                                descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                                bind(capsuleExample())
                            }
                        },
                        update = { it.setExpanded(showControls) },
                    )
                    Box(Modifier.matchParentSize().clickable(
                        role = Role.Button,
                        onClickLabel = strings.get(R.string.floating_progress_toggle, strings.get(R.string.control_main)),
                    ) { showControls = !showControls })
                }
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        R.string.floating_guide_tap to R.string.floating_guide_tap_desc,
                        R.string.floating_guide_drag to R.string.floating_guide_drag_desc,
                        R.string.floating_guide_stop to R.string.floating_guide_stop_desc,
                    ).forEach { (actionLabel, resultLabel) ->
                        val tileContent: @Composable () -> Unit = {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(strings.get(actionLabel), style = MaterialTheme.typography.labelMedium,
                                    color = colors.primary, textAlign = TextAlign.Center)
                                Text(strings.get(resultLabel), style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                            }
                        }
                        val tileColor = if (isDark) colors.surfaceContainerHigh else colors.surfaceContainer
                        if (tokens.hyper) WithSafeSquircle {
                            Box(Modifier.weight(1f).fillMaxHeight().squircleSurface(color = tileColor, cornerRadius = thetaCorner(Corner.TILE))) { tileContent() }
                        } else Surface(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            shape = tokens.cardShape,
                            color = tileColor,
                        ) { tileContent() }
                    }
                }
            }
        }
        for ((heading, detail) in listOf(
            R.string.system_settings_overlay_when to R.string.system_settings_overlay_when_detail,
            R.string.system_settings_overlay_return to R.string.system_settings_overlay_return_detail,
            R.string.main_screen_pause to R.string.main_screen_pause_guide,
            R.string.system_settings_overlay_stop to R.string.system_settings_overlay_stop_detail,
        )) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(strings.get(heading), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleSmall)
                SettingsHintText(strings.get(detail))
            }
        }
    }
}

@Composable
private fun QuickBallSettings(host: ThetaApplication) {
    val strings = uiStrings()
    val ball = host.quickFloatingBall
    val enabled by ball.enabled.collectAsState()
    var failed by remember { mutableStateOf(false) }
    val preferences = remember(host) { WakeupPreferences.inDirectory(host.noBackupFilesDir) }
    val preference by preferences.state.collectAsState()
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    AssistantWakeSettings(preference.destination, { destination ->
        if (!saving && destination != preference.destination) scope.launch {
            saving = true
            try {
                withContext(Dispatchers.IO) { preferences.update { it.copy(destination = destination) } }
                failed = false
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { failed = true }
            finally { saving = false }
        }
    }) {
        failed = runCatching { host.startActivity(QuickEntryContract.shortcutIntent(host)) }.isFailure
    }
    if (failed) Text(strings.get(R.string.chat_operation_failed), color = MaterialTheme.colorScheme.error)
    SettingsCard {
        SettingsSwitchRow(strings.get(R.string.quick_ball_title), enabled, ball::setEnabled,
            strings.get(R.string.quick_ball_description))
        val hidden by ball.hidden.collectAsState()
        if (enabled && hidden) {
            SettingsCardDivider()
            SettingsLink(strings.get(R.string.ball_resume), strings.get(R.string.ball_asleep)) { ball.setEnabled(true) }
        }
        SettingsCardDivider()
        BallOptionsLink(ball, remember(host) { QuickWorkflowPresets(host) })
    }
    if (enabled) SettingsHintText(strings.get(R.string.quick_ball_recovery))
}

@Composable
internal fun AssistantWakeSettings(destination: WakeupDestination, select: (WakeupDestination) -> Unit, open: () -> Unit) {
    val strings = uiStrings()
    SettingsSectionTitle(strings.get(R.string.quick_assistant_entry))
    SettingsCard {
        WakeupDestinationRows(destination, select)
        SettingsCardDivider()
        SettingsLink(strings.get(R.string.quick_open), strings.get(R.string.quick_open_hint), onClick = open)
    }
    SettingsHintText(strings.get(R.string.quick_open_permission))
}

@Composable
private fun QuickWorkflows(host: ThetaApplication) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val ball = host.quickFloatingBall
    val store = remember(host) { QuickWorkflowPresets(host) }
    var items by remember { mutableStateOf(store.read()) }
    var widgetExtra by remember { mutableStateOf(store.widgetExtra()?.id) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = items.firstOrNull { it.id == editingId }
    var adding by rememberSaveable { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun update(action: () -> List<QuickWorkflowPreset>) {
        runCatching { action() }.onSuccess {
            items = it
            widgetExtra = store.widgetExtra()?.id
            ball.refresh()
            failed = false
        }.onFailure { failed = true }
    }
    SettingsSectionTitle(strings.get(R.string.quick_workflow_title))
    if (failed) Text(strings.get(R.string.quick_workflow_failed), color = MaterialTheme.colorScheme.error)
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(strings.get(R.string.quick_workflow_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items.forEachIndexed { index, item ->
            SettingsCardDivider()
            Column(Modifier.fillMaxWidth().padding(horizontal = tokens.pageInset, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        if (item.prompt.isNotBlank()) Text(item.prompt, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (index == 0) SettingsStatusBadge(strings.get(R.string.quick_workflow_pinned), positive = true)
                            if (item.id == widgetExtra) SettingsStatusBadge(strings.get(R.string.quick_widget_extra), positive = true)
                            if (item.attachScreenshot) SettingsStatusBadge(strings.get(R.string.quick_workflow_screenshot), positive = false)
                        }
                    }
                    ItemMenu(strings.get(R.string.item_actions, item.title), listOf(
                        ItemAction(R.string.quick_workflow_edit, true) { editingId = item.id },
                        ItemAction(R.string.quick_workflow_pin, index != 0) { update { store.pin(item.id) } },
                        ItemAction(if (widgetExtra == item.id) R.string.quick_widget_hide else R.string.quick_widget_show, index != 0) {
                            update { store.setWidgetExtra(item.id.takeUnless { it == widgetExtra }) }
                        },
                        ItemAction(R.string.quick_workflow_delete, true) { update { store.remove(item.id) } },
                    ))
                }
            }
        }
        SettingsCardDivider()
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset)) {
            ThetaSecondaryButton(onClick = { adding = true }, enabled = items.size < QuickWorkflowPresets.MAX_ITEMS,
                modifier = Modifier.fillMaxWidth()) {
                Text(strings.get(R.string.quick_workflow_add))
            }
        }
    }
    if (adding || editing != null) {
        QuickWorkflowEditor(editing, dismiss = { adding = false; editingId = null }) { title, prompt, screenshot ->
            val previous = editing
            runCatching {
                if (previous == null) store.add(title, prompt, screenshot)
                else store.edit(previous.copy(title = title, prompt = prompt, attachScreenshot = screenshot))
            }.onSuccess { items = it; adding = false; editingId = null; failed = false; ball.refresh() }
                .onFailure { failed = true }
        }
    }
}

@Composable
private fun QuickWorkflowEditor(item: QuickWorkflowPreset?, dismiss: () -> Unit,
    save: (String, String, Boolean) -> Unit,
) {
    val strings = uiStrings()
    var title by rememberSaveable(item?.id) { mutableStateOf(item?.title.orEmpty()) }
    var prompt by rememberSaveable(item?.id) { mutableStateOf(item?.prompt.orEmpty()) }
    var screenshot by rememberSaveable(item?.id) { mutableStateOf(item?.attachScreenshot ?: false) }
    ThetaDialog(
        title = strings.get(if (item == null) R.string.quick_workflow_add else R.string.quick_workflow_edit),
        onDismissRequest = dismiss,
        confirmLabel = strings.get(R.string.quick_workflow_save),
        onConfirm = { save(title.trim(), prompt, screenshot) },
        confirmEnabled = title.isNotBlank(),
        dismissLabel = strings.get(R.string.quick_workflow_cancel),
        onDismiss = dismiss,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaTextField(title, { if (it.length <= QuickWorkflowPresets.MAX_TITLE) title = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(strings.get(R.string.quick_workflow_name)) }, singleLine = true)
            ThetaTextField(prompt, { if (it.length <= QuickWorkflowPresets.MAX_PROMPT) prompt = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(strings.get(R.string.quick_workflow_prompt)) }, maxLines = 5)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(value = screenshot, role = Role.Switch, onValueChange = { screenshot = it }),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(strings.get(R.string.quick_workflow_screenshot), Modifier.weight(1f))
                ThetaSwitch(screenshot, onCheckedChange = null)
            }
        }
    }
}
