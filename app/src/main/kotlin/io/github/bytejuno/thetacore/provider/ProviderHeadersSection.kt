package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.*

@Composable
internal fun SecretVisibilityButton(shown: Boolean, enabled: Boolean, change: () -> Unit) {
    val strings = uiStrings()
    ThetaIconButton(onClick = change, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility),
            strings.get(if (shown) R.string.provider_key_hide else R.string.provider_key_show))
    }
}

@Composable
internal fun ProviderHeadersSection(rows: List<HeaderDraft>, enabled: Boolean, change: (List<HeaderDraft>) -> Unit) {
    val strings = uiStrings()
    var expanded by remember { mutableStateOf(rows.isNotEmpty()) }
    ProviderExpandRow(strings.get(R.string.provider_custom_headers), expanded, enabled) { expanded = !expanded }
    ThetaExpandable(expanded, spacing = 8.dp) {
        rows.forEach { row -> key(row.id) {
            var shown by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth()) {
                ThetaTextField(row.key, { value -> change(rows.map { if (it.id == row.id) it.copy(key = value) else it }) },
                    enabled = enabled, singleLine = true, modifier = Modifier.weight(1f),
                    label = { Text(strings.get(R.string.provider_header_key)) })
                ThetaIconButton(enabled = enabled, onClick = { change(rows.filterNot { it.id == row.id }) }, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.ic_chat_delete), strings.get(R.string.provider_header_remove))
                }
            }
            ThetaTextField(row.value, { value -> change(rows.map { if (it.id == row.id) it.copy(value = value) else it }) },
                enabled = enabled, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                label = { Text(strings.get(R.string.provider_header_value)) },
                trailingIcon = { SecretVisibilityButton(shown, enabled) { shown = !shown } })
        } }
        validateHeaderDrafts(rows).error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
        ThetaSecondaryButton(enabled = enabled && rows.size < 32, onClick = { change(rows + HeaderDraft()) }) {
            Text(strings.get(R.string.provider_header_add))
        }
    }
}
