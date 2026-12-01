package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.8.dp, colors.error.copy(alpha = 0.28f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.weight(1f)
                    .clickable(onClickLabel = strings.get(R.string.chat_approval_settings), onClick = onApproval)
                    .heightIn(min = 42.dp)
                    .padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(strings.get(R.string.chat_full_auto_banner), style = MaterialTheme.typography.labelMedium)
            }
            val switchLabel = strings.get(R.string.chat_full_auto_switch_balanced)
            TooltipBox(
                positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
                tooltip = { PlainTooltip { Text(switchLabel) } },
                state = rememberTooltipState(),
            ) {
                IconButton(onClick = onBalanced, modifier = Modifier.size(42.dp)) {
                    Icon(painterResource(R.drawable.ic_chat_switch_back), switchLabel, Modifier.size(18.dp))
                }
            }
        }
    }
}
