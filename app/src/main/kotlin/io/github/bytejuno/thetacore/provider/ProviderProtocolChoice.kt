package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.plugin.ProviderTemplateProtocol
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.uiStrings

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProviderProtocolChoice(protocol: String, enabled: Boolean, select: (String) -> Unit) {
    val strings = uiStrings()
    val protocols = listOf(
        Triple(ProviderTemplateProtocol.OPENAI_CHAT.wire, R.string.responses_chat, R.string.providers_chat_protocol_hint),
        Triple(ProviderTemplateProtocol.OPENAI_RESPONSES.wire, R.string.responses_native, R.string.responses_native_hint),
        Triple(ProviderTemplateProtocol.ANTHROPIC.wire, R.string.anthropic_protocol, R.string.anthropic_hint),
        Triple(ProviderTemplateProtocol.GEMINI.wire, R.string.gemini_protocol, R.string.gemini_hint),
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.get(R.string.responses_protocol), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            protocols.forEach { (wire, label, _) ->
                ThetaFilterChip(protocol == wire, { select(wire) }, strings.get(label), enabled = enabled)
            }
        }
        protocols.firstOrNull { it.first == protocol }?.let { (_, _, hint) ->
            Text(
                strings.get(hint),
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
