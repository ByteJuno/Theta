package io.github.bytejuno.thetacore.settings

import io.github.bytejuno.thetacore.ui.theme.ThetaPageWindow
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.painterResource
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun AddAction(label: Int, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(painterResource(R.drawable.ic_chat_new), uiStrings().get(label))
    }
}

internal class ItemAction(val label: Int, val enabled: Boolean, val run: () -> Unit)

@Composable
internal fun ItemMenu(description: String, actions: List<ItemAction>) {
    val strings = uiStrings()
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_session_more), description, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ThetaPageWindow { DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            actions.forEach { action ->
                DropdownMenuItem(text = { Text(strings.get(action.label)) }, enabled = action.enabled, onClick = {
                    expanded = false
                    action.run()
                })
            }
        } }
    }
}
