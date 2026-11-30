package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatFullAutoBanner(onApproval: () -> Unit, onBalanced: () -> Unit) {
    val strings = uiStrings()
    Surface(color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer, shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).clickable(onClickLabel = strings.get(R.string.chat_approval_settings), onClick = onApproval)
                .heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), contentAlignment = Alignment.CenterStart) {
                Text(strings.get(R.string.chat_full_auto_banner), style = MaterialTheme.typography.labelMedium)
            }
            val switchLabel = strings.get(R.string.chat_full_auto_switch_balanced)
            TooltipBox(positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
                tooltip = { PlainTooltip { Text(switchLabel) } }, state = rememberTooltipState()) {
                IconButton(onClick = onBalanced) {
                    Icon(painterResource(R.drawable.ic_chat_switch_back), switchLabel)
                }
            }
        }
    }
}
