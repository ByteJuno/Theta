package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.plugin.ProviderTemplateProtocol
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun ProviderProtocolChoice(protocol: String, enabled: Boolean, select: (String) -> Unit) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val protocols = listOf(
        Triple(ProviderTemplateProtocol.OPENAI_CHAT.wire, R.string.responses_chat, R.string.providers_chat_protocol_hint),
        Triple(ProviderTemplateProtocol.OPENAI_RESPONSES.wire, R.string.responses_native, R.string.responses_native_hint),
        Triple(ProviderTemplateProtocol.ANTHROPIC.wire, R.string.anthropic_protocol, R.string.anthropic_hint),
        Triple(ProviderTemplateProtocol.GEMINI.wire, R.string.gemini_protocol, R.string.gemini_hint),
    )
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            strings.get(R.string.responses_protocol),
            modifier = Modifier.padding(start = 4.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = if (tokens.hyper) colors.onSurfaceVariant else colors.primary,
        )
        protocols.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (wire, label, _) ->
                    val selected = protocol == wire
                    val cardContent: @Composable () -> Unit = {
                        Column(
                            Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LlmBrandBadge(
                                    resolveProviderBrand(protocol = wire),
                                    modifier = if (enabled) Modifier else Modifier.alpha(0.45f),
                                    size = 26.dp,
                                )
                                ThetaChoiceIndicator(selected = selected, enabled = enabled)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                strings.get(label),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = when {
                                    !enabled -> colors.disabledContentColor
                                    selected && tokens.hyper -> colors.primary
                                    selected -> colors.onPrimaryContainer
                                    else -> colors.onSurface
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (tokens.hyper) {
                        val source = remember { MutableInteractionSource() }
                        val bg = when {
                            selected -> colors.primaryContainer.copy(alpha = if (isDark) 0.55f else 0.75f)
                            isDark -> colors.surfaceContainerLow
                            else -> colors.surfaceContainerLowest
                        }
                        WithSafeSquircle {
                            Box(
                                Modifier.weight(1f).fillMaxHeight().heightIn(min = 72.dp)
                                    .hyperPressScale(enabled, source)
                                    .squircleSurface(color = bg, cornerRadius = 16.dp)
                                    .selectable(
                                        selected = selected, enabled = enabled, role = Role.RadioButton,
                                        interactionSource = source, indication = null, onClick = { select(wire) },
                                    ),
                            ) { cardContent() }
                        }
                    } else {
                        val bg = when {
                            selected -> colors.primaryContainer.copy(alpha = if (isDark) 0.55f else 0.68f)
                            isDark -> colors.surfaceContainerLow
                            else -> colors.surfaceContainerLowest
                        }
                        val border = BorderStroke(
                            if (selected) 1.5.dp else 0.7.dp,
                            if (selected) colors.primary else colors.outlineVariant.copy(alpha = if (isDark) 0.36f else 0.48f),
                        )
                        Surface(
                            modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 72.dp),
                            shape = RoundedCornerShape(16.dp), color = bg, border = border,
                        ) {
                            Box(Modifier.fillMaxSize().selectable(
                                selected = selected, enabled = enabled, role = Role.RadioButton, onClick = { select(wire) },
                            )) { cardContent() }
                        }
                    }
                }
            }
        }
        protocols.firstOrNull { it.first == protocol }?.let { (_, _, hint) ->
            Text(
                strings.get(hint),
                modifier = Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
