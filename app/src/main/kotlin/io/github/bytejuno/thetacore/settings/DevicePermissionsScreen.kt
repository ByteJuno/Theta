package io.github.bytejuno.thetacore.settings

import android.content.Context
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.openAccessibilitySettings
import io.github.bytejuno.thetacore.root.RootPermissionCheck
import io.github.bytejuno.thetacore.root.RootPermissionState
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSubpageTransition
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ListView

internal enum class DeviceControlReadiness { ROOT, ACCESSIBILITY, NOT_READY }

private sealed interface DeviceHubRoute {
    data object Hub : DeviceHubRoute
    data class Detail(val section: DeviceSection) : DeviceHubRoute
}

/** Same passive inputs as ScreenRuntime; overlay permission is not a control backend. */
internal data class DevicePermissionsStatus(val root: Boolean, val accessibility: Boolean,
    val access: Map<DeviceAccess, Boolean?> = emptyMap()) {
    val control get() = when {
        root -> DeviceControlReadiness.ROOT
        accessibility -> DeviceControlReadiness.ACCESSIBILITY
        else -> DeviceControlReadiness.NOT_READY
    }
}

@Composable
internal fun DevicePermissionsScreen(back: () -> Unit,
    initialSection: DeviceSection = DeviceSection.ALL,
    manageModels: () -> Unit = {},
    checkPermission: suspend (Context) -> RootPermissionCheck? = { RootRuntime.checkPermission(it) },
) {
    val context = LocalContext.current
    val root by RootRuntime.readiness.collectAsState()
    val accessibility by ThetaAccessibilityService.readiness.collectAsState()
    val checkState by RootRuntime.permissionCheck.collectAsState()
    val access = rememberDeviceAccess()
    var settingsFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val status = DevicePermissionsStatus(root, accessibility, access)
    var selected by rememberSaveable(initialSection) {
        mutableStateOf(initialSection.takeUnless { it == DeviceSection.ALL })
    }
    val detail = selected
    var lastDetail by remember { mutableStateOf<DeviceSection?>(null) }
    SideEffect { if (detail != null) lastDetail = detail }
    val hubRoute: DeviceHubRoute = detail?.let(DeviceHubRoute::Detail) ?: DeviceHubRoute.Hub
    fun up() {
        if (initialSection == DeviceSection.ALL) selected = null else back()
    }
    ThetaSubpageTransition(
        targetState = hubRoute,
        depthOf = { if (it is DeviceHubRoute.Hub) 0 else 1 },
    ) { activeRoute ->
        if (activeRoute is DeviceHubRoute.Hub) {
            DeviceAccessHub(status, back) { settingsFailed = false; selected = it }
        } else {
            val shown = detail ?: lastDetail ?: (activeRoute as DeviceHubRoute.Detail).section
            DevicePermissionsContent(status, checkState, settingsFailed,
                initialSection = shown, back = ::up, checkRoot = {
                    scope.launch { checkPermission(context) }
                }, openAccessibility = { settingsFailed = !openAccessibilitySettings(context) },
                openAccess = { settingsFailed = !openDeviceAccess(context, it) },
                screenOptions = {
                    (context.applicationContext as? io.github.bytejuno.thetacore.ThetaApplication)?.let {
                        ScreenOptions(it, manageModels)
                    }
                },
                accessibilityContent = { AccessibilityEnhancementControls() },
                notificationContent = { io.github.bytejuno.thetacore.notification.NotificationPermissionCard() },
                virtualDisplayContent = { io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayControls() },
                backgroundContent = { io.github.bytejuno.thetacore.BackgroundDiagnostics() })
        }
    }
}

@Composable
private fun DeviceAccessHub(status: DevicePermissionsStatus, back: () -> Unit, open: (DeviceSection) -> Unit) {
    val strings = uiStrings()
    val common = listOf(
        DeviceSection.OPTIONAL,
        DeviceSection.BACKGROUND,
        DeviceSection.DELIVERY,
        DeviceSection.ALARMS,
        DeviceSection.LISTENER,
    )
    val controls = listOf(DeviceSection.CONTROL, DeviceSection.ACCESSIBILITY, DeviceSection.VIRTUAL)
    SettingsPage(strings.get(R.string.device_permissions_title), back) {
        SettingsSectionTitle(strings.get(R.string.access_hub_daily))
        SettingsItemGroup(common.size) { index ->
            val item = common[index]
            val summary = when (item) {
                DeviceSection.OPTIONAL -> strings.get(R.string.access_hub_enabled,
                    status.access.values.count { it == true }, DeviceAccess.entries.size)
                DeviceSection.BACKGROUND -> when (status.access[DeviceAccess.BATTERY]) {
                    true -> strings.get(R.string.system_settings_background_exempt)
                    false -> strings.get(R.string.system_settings_background_restricted)
                    null -> null
                }
                DeviceSection.DELIVERY -> deliverySummary(rememberDeliveryStatus(status.access[DeviceAccess.NOTIFICATIONS]))
                else -> null
            }
            SettingsLink(strings.get(item.label), summary) { open(item) }
        }
        SettingsSectionTitle(strings.get(R.string.access_hub_control))
        SettingsItemGroup(controls.size) { index ->
            val item = controls[index]
            val summary = when (item) {
                DeviceSection.CONTROL -> strings.get(status.control.label)
                DeviceSection.ACCESSIBILITY -> strings.get(if (status.accessibility)
                    R.string.system_settings_ready else R.string.system_settings_not_ready)
                else -> null
            }
            SettingsLink(strings.get(item.label), summary) { open(item) }
        }
        SettingsCard { SettingsLink(strings.get(R.string.access_all), null) { open(DeviceSection.ALL) } }
    }
}

@Composable
internal fun DevicePermissionsContent(status: DevicePermissionsStatus, checkState: RootPermissionState,
    settingsFailed: Boolean, back: () -> Unit, checkRoot: () -> Unit,
    openAccessibility: () -> Unit, openAccess: (DeviceAccess) -> Unit,
    initialSection: DeviceSection = DeviceSection.ALL,
    screenOptions: @Composable () -> Unit = {},
    notificationContent: @Composable () -> Unit = {},
    accessibilityContent: @Composable () -> Unit = {},
    virtualDisplayContent: @Composable () -> Unit = {},
    backgroundContent: @Composable () -> Unit = {},
) {
    val strings = uiStrings()
    var section by rememberSaveable(initialSection) { mutableStateOf(initialSection) }
    var deliveryParent by rememberSaveable(initialSection) { mutableStateOf<DeviceSection?>(null) }
    var directory by remember { mutableStateOf(false) }
    val title = if (section == DeviceSection.ALL) R.string.device_permissions_title else section.label
    if (directory) DeviceSectionDirectory(section, { directory = false }) {
        deliveryParent = null
        section = it
        directory = false
    }
    fun up() {
        val parent = deliveryParent
        if (parent == null) back() else { section = parent; deliveryParent = null }
    }
    androidx.activity.compose.BackHandler(enabled = !directory && LocalThetaPageActive.current) { up() }
    ThetaSubpageTransition(
        targetState = section,
        depthOf = { if (it == DeviceSection.DELIVERY && deliveryParent != null) 1 else 0 },
    ) { activeSection ->
        val activeTitle = if (activeSection == DeviceSection.ALL) R.string.device_permissions_title else activeSection.label
        SettingsPage(strings.get(activeTitle), ::up, headerAction = {
            SettingsHeaderIconAction(
                symbol = MiuixIcons.Symbol.ListView,
                fallbackDrawable = R.drawable.ic_session_groups,
                description = strings.get(R.string.access_directory),
            ) { directory = true }
        }) {
            fun show(group: DeviceSection) = activeSection == DeviceSection.ALL || activeSection == group
            if (show(DeviceSection.OPTIONAL)) {
                DeviceAccessOverview(status.access, openAccess)
                CalendarAccessCard()
                if (android.os.Build.VERSION.SDK_INT >= 36) AppFunctionAccessCard()
                PersonalAccessCard()
                ActivityAccessCard()
            }
            if (show(DeviceSection.BACKGROUND)) backgroundContent()
            if (activeSection == DeviceSection.DELIVERY || show(DeviceSection.OPTIONAL)) {
                val delivery = rememberDeliveryStatus(status.access[DeviceAccess.NOTIFICATIONS])
                if (activeSection == DeviceSection.DELIVERY) NotificationDeliverySettings(delivery)
                else SettingsCard {
                    SettingsLink(strings.get(R.string.delivery_title), deliverySummary(delivery)) {
                        deliveryParent = activeSection
                        section = DeviceSection.DELIVERY
                    }
                }
            }
            if (show(DeviceSection.ALARMS) || activeSection == DeviceSection.OPTIONAL)
                io.github.bytejuno.thetacore.automation.TaskAlarmAccess()
            if (settingsFailed) Text(strings.get(R.string.device_settings_failed), color = MaterialTheme.colorScheme.error)
            if (show(DeviceSection.CONTROL)) {
                DeviceControlCards(status, checkState, checkRoot)
                screenOptions()
                SystemWriteAccessCard()
            }
            if (show(DeviceSection.ACCESSIBILITY)) {
                PermissionCard(R.string.device_accessibility_title,
                    if (status.accessibility) R.string.system_settings_ready else R.string.system_settings_not_ready, status.accessibility) {
                    SystemSettingsButton(strings.get(R.string.device_accessibility_open), openAccessibility)
                }
                accessibilityContent()
            }
            if (show(DeviceSection.VIRTUAL)) virtualDisplayContent()
            if (show(DeviceSection.LISTENER)) notificationContent()
        }
    }
}

@Composable
private fun DeviceSectionDirectory(current: DeviceSection, dismiss: () -> Unit, choose: (DeviceSection) -> Unit) {
    val strings = uiStrings()
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()
            .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(strings.get(R.string.access_directory), style = MaterialTheme.typography.titleLarge)
            SettingsItemGroup(DeviceSection.entries.size) { index ->
                val item = DeviceSection.entries[index]
                SettingsRadioRow(strings.get(item.label), current == item) { choose(item) }
            }
        }
    }
}

@Composable
private fun DeviceControlCards(status: DevicePermissionsStatus, checkState: RootPermissionState, checkRoot: () -> Unit) {
    val strings = uiStrings()
    SettingsSectionTitle(strings.get(R.string.device_diag_overview_title))
    val controlReady = status.control != DeviceControlReadiness.NOT_READY
    val activeChannelName = strings.get(when (status.control) {
        DeviceControlReadiness.ROOT -> R.string.device_diag_channel_root
        DeviceControlReadiness.ACCESSIBILITY -> R.string.device_diag_channel_a11y
        DeviceControlReadiness.NOT_READY -> R.string.device_diag_channel_none
    })
    PermissionCard(R.string.device_control_title,
        if (controlReady) R.string.system_settings_ready else R.string.system_settings_not_ready,
        controlReady) {
        Text(
            strings.get(R.string.device_diag_channel_label, activeChannelName),
            style = MaterialTheme.typography.titleSmall,
            color = if (controlReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            strings.get(if (controlReady) R.string.device_diag_action_ok else R.string.device_diag_action_needed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (controlReady) Text(strings.get(status.control.label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(strings.get(R.string.device_permissions_advisory), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    PermissionCard(R.string.device_root_title,
        if (status.root) R.string.system_settings_ready else R.string.system_settings_not_ready, status.root) {
        Text(strings.get(R.string.device_root_explicit), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val rootActionLabel = strings.get(when {
            checkState.checking -> R.string.device_root_checking
            checkState.cleanupPending -> R.string.device_root_cleanup_waiting
            else -> R.string.device_root_check
        })
        if (status.root) {
            ThetaSecondaryButton(onClick = checkRoot, enabled = !checkState.inFlight) { Text(rootActionLabel) }
        } else {
            ThetaPrimaryButton(onClick = checkRoot, enabled = !checkState.inFlight) { Text(rootActionLabel) }
        }
        if (checkState.checking) ThetaLinearProgress(Modifier.fillMaxWidth())
        checkState.result?.takeUnless { it == RootPermissionCheck.CONFIRMED }?.let {
            Text(strings.get(when (it) {
                RootPermissionCheck.CONFIRMED -> R.string.device_root_success
                RootPermissionCheck.DENIED -> R.string.device_root_denied
                RootPermissionCheck.UNAVAILABLE -> R.string.device_root_unavailable
                RootPermissionCheck.FAILED -> R.string.device_root_failed
                RootPermissionCheck.TIMED_OUT -> R.string.device_root_timeout
                RootPermissionCheck.CANCELLED -> R.string.device_root_cancelled
            }), style = MaterialTheme.typography.bodySmall, color = if (it == RootPermissionCheck.CONFIRMED) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
        }
        if (checkState.cleanupPending) {
            Text(strings.get(R.string.device_root_cleanup_blocked), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Text(strings.get(R.string.device_root_cleanup_recovery), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (checkState.result in setOf(RootPermissionCheck.TIMED_OUT, RootPermissionCheck.CANCELLED)) {
            Text(strings.get(R.string.device_root_cleanup_complete), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal val DeviceControlReadiness.label: Int get() = when (this) {
    DeviceControlReadiness.ROOT -> R.string.device_control_root
    DeviceControlReadiness.ACCESSIBILITY -> R.string.device_control_accessibility
    DeviceControlReadiness.NOT_READY -> R.string.device_control_not_ready
}

@Composable
internal fun PermissionCard(title: Int, state: Int, ready: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(tokens.pageInset), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PermissionStatusHeading(uiStrings().get(title), uiStrings().get(state), ready)
            content()
        }
    }
}
