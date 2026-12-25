package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal fun ProviderHeadersSection(rows: List<HeaderDraft>, enabled: Boolean, change: (List<HeaderDraft>) -> Unit) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    var expanded by remember { mutableStateOf(rows.isNotEmpty()) }
    ProviderExpandRow(strings.get(R.string.provider_custom_headers), expanded, enabled) { expanded = !expanded }
    ThetaExpandable(expanded, spacing = 8.dp) {
        rows.forEach { row -> key(row.id) {
            var shown by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ThetaTextField(row.key, { value -> change(rows.map { if (it.id == row.id) it.copy(key = value) else it }) },
                    enabled = enabled, singleLine = true, modifier = Modifier.weight(1f),
                    label = { Text(strings.get(R.string.provider_header_key)) })
                ThetaIconButton(enabled = enabled, onClick = { change(rows.filterNot { it.id == row.id }) }, modifier = Modifier.size(48.dp)) {
                    if (hyper) {
                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Delete), strings.get(R.string.provider_header_remove), Modifier.size(20.dp))
                    } else {
                        Icon(painterResource(R.drawable.ic_chat_delete), strings.get(R.string.provider_header_remove), Modifier.size(20.dp))
                    }
                }
            }
            ThetaSecretTextField(
                value = row.value,
                onValueChange = { value -> change(rows.map { if (it.id == row.id) it.copy(value = value) else it }) },
                visible = shown,
                onToggleVisible = { shown = !shown },
                toggleDescription = strings.get(if (shown) R.string.provider_key_hide else R.string.provider_key_show),
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(strings.get(R.string.provider_header_value)) },
            )
        } }
        validateHeaderDrafts(rows).error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
        ThetaSecondaryButton(enabled = enabled && rows.size < 32, onClick = { change(rows + HeaderDraft()) }) {
            Text(strings.get(R.string.provider_header_add))
        }
    }
}
