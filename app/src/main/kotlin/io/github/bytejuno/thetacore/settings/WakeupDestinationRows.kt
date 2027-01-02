package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.entry.WakeupDestination
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun WakeupDestinationRows(selected: WakeupDestination, onSelect: (WakeupDestination) -> Unit) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    Text(
        strings.get(R.string.wakeup_destination_title),
        Modifier.fillMaxWidth().padding(start = tokens.pageInset, end = tokens.pageInset, top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SettingsRadioGroup {
        SettingsRadioRow(
            label = strings.get(R.string.wakeup_destination_quick_ask),
            subtitle = strings.get(R.string.wakeup_destination_quick_ask_desc),
            selected = selected == WakeupDestination.QUICK_ASK,
            onClick = { onSelect(WakeupDestination.QUICK_ASK) },
        )
        SettingsCardDivider()
        SettingsRadioRow(
            label = strings.get(R.string.wakeup_destination_full_chat),
            subtitle = strings.get(R.string.wakeup_destination_full_chat_desc),
            selected = selected == WakeupDestination.FULL_CHAT,
            onClick = { onSelect(WakeupDestination.FULL_CHAT) },
        )
    }
}
