package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatReadingTopBar(snapshot: ChatUiSnapshot, enabled: Boolean, openDrawer: () -> Unit,
    openModel: () -> Unit, newSession: () -> Unit, modeAction: @Composable () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val model = snapshot.models.catalog.model(snapshot.models.catalog.bindings.activeChatModelRef)
    val modelEnabled = !snapshot.models.saving && !snapshot.persona.busy
    CenterAlignedTopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = tokens.canvas),
        navigationIcon = {
            val navSource = remember { MutableInteractionSource() }
            IconButton(
                onClick = openDrawer,
                interactionSource = navSource,
                modifier = Modifier.hyperPressScale(true, navSource),
            ) {
                if (tokens.hyper) {
                    Surface(shape = CircleShape, color = tokens.composerContainer, modifier = Modifier.size(40.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_chat_menu), strings.get(R.string.chat_open_drawer), Modifier.size(20.dp))
                        }
                    }
                } else {
                    Icon(painterResource(R.drawable.ic_chat_menu), strings.get(R.string.chat_open_drawer), Modifier.size(22.dp))
                }
            }
        },
        title = {
            val titleContent: @Composable () -> Unit = {
                Column(
                    Modifier.widthIn(max = 220.dp).heightIn(min = 48.dp)
                        .padding(horizontal = if (tokens.hyper) 16.dp else 14.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(model?.label ?: strings.get(R.string.chat_profile_unconfigured),
                            Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                    }
                    Text(snapshot.persona.label ?: strings.get(R.string.reading_default_assistant),
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (tokens.hyper) {
                val modelSource = remember { MutableInteractionSource() }
                WithSafeSquircle {
                    Box(
                        Modifier
                            .hyperPressScale(modelEnabled, modelSource)
                            .squircleSurface(color = tokens.composerContainer, cornerRadius = 22.dp)
                            .clickable(
                                enabled = modelEnabled,
                                role = Role.Button,
                                interactionSource = modelSource,
                                indication = null,
                                onClick = openModel,
                            ),
                    ) { titleContent() }
                }
            } else {
                Surface(
                    onClick = openModel,
                    enabled = modelEnabled,
                    shape = CircleShape,
                    color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
                    border = BorderStroke(0.6.dp, colors.outlineVariant.copy(alpha = if (isDark) 0.35f else 0.45f)),
                ) { titleContent() }
            }
        },
        actions = {
            modeAction()
            val newSource = remember { MutableInteractionSource() }
            IconButton(
                enabled = enabled,
                onClick = newSession,
                interactionSource = newSource,
                modifier = Modifier.hyperPressScale(enabled, newSource),
            ) {
                if (tokens.hyper) {
                    Surface(shape = CircleShape, color = tokens.composerContainer, modifier = Modifier.size(40.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_chat_new), strings.get(R.string.chat_new), Modifier.size(20.dp))
                        }
                    }
                } else {
                    Icon(painterResource(R.drawable.ic_chat_new), strings.get(R.string.chat_new), Modifier.size(22.dp))
                }
            }
        },
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}

@Composable
internal fun ChatAssistantLabel() {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource(R.drawable.ic_theta_mark), null, Modifier.size(24.dp))
        Text(uiStrings().get(R.string.app_name), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }
}

@Composable
internal fun ChatComposerMode(mode: ApprovalMode, open: () -> Unit, modifier: Modifier = Modifier) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val label = when (mode) {
        ApprovalMode.BALANCED -> R.string.reading_balanced_mode
        ApprovalMode.STRICT -> R.string.reading_strict_mode
        ApprovalMode.FULL_AUTO -> R.string.reading_auto_mode
    }
    val (pillBg, pillFg) = when (mode) {
        ApprovalMode.FULL_AUTO -> colors.errorContainer.copy(alpha = if (tokens.hyper) 0.85f else 0.72f) to colors.onErrorContainer
        ApprovalMode.STRICT -> colors.primaryContainer.copy(alpha = if (tokens.hyper) 0.78f else 0.58f) to colors.onPrimaryContainer
        ApprovalMode.BALANCED -> colors.surfaceContainerHigh.copy(alpha = if (tokens.hyper) 0.92f else 0.75f) to colors.onSurfaceVariant
    }
    if (tokens.hyper) {
        val source = remember { MutableInteractionSource() }
        Box(
            modifier = modifier
                .heightIn(min = 48.dp)
                .hyperPressScale(true, source)
                .clickable(role = Role.Button, interactionSource = source, indication = null, onClick = open)
                .padding(horizontal = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            WithSafeSquircle {
                Box(Modifier.squircleSurface(color = pillBg, cornerRadius = 11.dp).padding(horizontal = 10.dp, vertical = 5.dp)) {
                    Text(
                        strings.get(label),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = pillFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        return
    }
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = open)
            .padding(horizontal = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(shape = CircleShape, color = pillBg, contentColor = pillFg) {
            Text(
                strings.get(label),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
