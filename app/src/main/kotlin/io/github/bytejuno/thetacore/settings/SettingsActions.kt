package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaDropdownMenu
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.ThetaMenuItem
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun AddAction(label: Int, enabled: Boolean, onClick: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    ThetaIconButton(onClick = onClick, enabled = enabled) {
        if (tokens.hyper) {
            Surface(shape = CircleShape, color = tokens.composerContainer, modifier = Modifier.size(38.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_chat_new), uiStrings().get(label), Modifier.size(20.dp))
                }
            }
        } else {
            Icon(painterResource(R.drawable.ic_chat_new), uiStrings().get(label))
        }
    }
}

internal class ItemAction(val label: Int, val enabled: Boolean, val run: () -> Unit)

@Composable
internal fun ItemMenu(description: String, actions: List<ItemAction>) {
    val strings = uiStrings()
    var expanded by remember { mutableStateOf(false) }
    Box {
        ThetaIconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_session_more), description, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ThetaDropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            actions.forEach { action ->
                ThetaMenuItem(text = { Text(strings.get(action.label)) }, enabled = action.enabled, onClick = {
                    expanded = false
                    action.run()
                })
            }
        }
    }
}
