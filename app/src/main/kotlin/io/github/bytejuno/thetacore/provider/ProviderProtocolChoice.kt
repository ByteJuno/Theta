package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.plugin.ProviderTemplateProtocol
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

@Composable
internal fun ProviderProtocolChoice(protocol: String, enabled: Boolean, select: (String) -> Unit) {
    val strings = uiStrings()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(strings.get(R.string.responses_protocol), style = MaterialTheme.typography.titleSmall)
        listOf(
            Triple(ProviderTemplateProtocol.OPENAI_CHAT.wire, R.string.responses_chat, R.string.providers_chat_protocol_hint),
            Triple(ProviderTemplateProtocol.OPENAI_RESPONSES.wire, R.string.responses_native, R.string.responses_native_hint),
            Triple(ProviderTemplateProtocol.ANTHROPIC.wire, R.string.anthropic_protocol, R.string.anthropic_hint),
            Triple(ProviderTemplateProtocol.GEMINI.wire, R.string.gemini_protocol, R.string.gemini_hint),
        ).forEach { (wire, label, hint) ->
            val selected = protocol == wire
            FilterChip(selected, { select(wire) }, enabled = enabled, label = { Text(strings.get(label)) })
            if (selected) {
                Text(
                    strings.get(hint),
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
