package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaPageActive
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun rememberDeviceAccess(): Map<DeviceAccess, Boolean?> {
    val context = LocalContext.current
    val active = LocalThetaPageActive.current
    var access by remember(context) { mutableStateOf(emptyMap<DeviceAccess, Boolean?>()) }
    LifecycleResumeEffect(context, active) {
        if (active) access = deviceAccessSnapshot(context)
        onPauseOrDispose { }
    }
    return access
}

@Composable
internal fun deviceAccessSummary(snapshot: Map<DeviceAccess, Boolean?>): String {
    val strings = uiStrings()
    return if (snapshot.isEmpty()) strings.get(R.string.device_access_unknown)
    else strings.get(R.string.device_access_overview, snapshot.values.count { it == true }, DeviceAccess.entries.size)
}

@Composable
internal fun DeviceAccessOverview(snapshot: Map<DeviceAccess, Boolean?>, open: (DeviceAccess) -> Unit) {
    val strings = uiStrings()
    var filter by rememberSaveable { mutableStateOf(false) }
    val items = DeviceAccess.entries.filter { !filter || snapshot[it] != true }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Box(Modifier.align(Alignment.CenterVertically)) {
            SettingsSectionTitle(deviceAccessSummary(snapshot))
        }
        ThetaFilterChip(filter, { filter = !filter }, strings.get(R.string.device_access_filter))
    }
    if (items.isEmpty()) SettingsHintText(strings.get(R.string.device_access_all_ready))
    SettingsItemGroup(items.size) { index ->
        val item = items[index]
        val active = snapshot[item]
        val status = strings.get(when {
            active == null -> R.string.device_access_unknown
            item == DeviceAccess.ASSISTANT -> if (active) R.string.device_access_selected else R.string.device_access_unselected
            item == DeviceAccess.BATTERY -> if (active) R.string.device_access_exempt else R.string.device_access_optimized
            active -> R.string.system_settings_granted
            else -> R.string.system_settings_not_granted
        })
        val compact = LocalDensity.current.fontScale > 1.25f
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(role = Role.Button) { open(item) }
            .padding(horizontal = LocalThetaThemeTokens.current.pageInset, vertical = 13.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(strings.get(item.title), style = MaterialTheme.typography.titleMedium)
                Text(strings.get(item.description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (compact) SettingsStatusBadge(status, active == true)
            }
            if (!compact) Box(Modifier.widthIn(max = 112.dp)) { SettingsStatusBadge(status, active == true) }
            Icon(painterResource(R.drawable.ic_settings_open_external), strings.get(R.string.system_settings_external),
                Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
