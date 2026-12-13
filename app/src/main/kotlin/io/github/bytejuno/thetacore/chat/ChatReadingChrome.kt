package io.github.bytejuno.thetacore.chat

import androidx.compose.ui.draw.clip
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
import io.github.bytejuno.thetacore.provider.LlmBrandBadge
import io.github.bytejuno.thetacore.provider.resolveModelBrand
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MiuixChatTopBar(snapshot: ChatUiSnapshot, enabled: Boolean, openDrawer: () -> Unit,
    openModel: () -> Unit, newSession: () -> Unit, modeAction: @Composable () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val activeRef = snapshot.models.catalog.bindings.activeChatModelRef
    val model = snapshot.models.catalog.model(activeRef)
    val otherRunning = snapshot.chat.activeSessionIds.any { it != snapshot.chat.sessionId }
    val sessionTitle = snapshot.chat.takeIf { it.messages.isNotEmpty() }?.let { chat ->
        chat.sessions.firstOrNull { it.sessionId == chat.sessionId }?.title?.takeIf { it.isNotBlank() }
    }
    CenterAlignedTopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        navigationIcon = {
            MiuixChromeButton(
                icon = R.drawable.ic_chat_menu,
                label = strings.get(R.string.chat_open_drawer),
                enabled = true,
                showBadge = otherRunning,
                click = openDrawer,
            )
        },
        title = {
            val source = remember { MutableInteractionSource() }
            val enabledModel = !snapshot.models.saving && !snapshot.persona.busy
            Surface(modifier = Modifier.hyperPressScale(enabledModel, source), shape = CircleShape,
                color = if (colors.surface.luminance() < 0.5f) colors.surfaceContainerHigh.copy(alpha = 0.94f) else colors.surfaceContainerLowest.copy(alpha = 0.94f),
                border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.25f))) {
                Row(Modifier
                    .clickable(enabled = enabledModel, role = Role.Button, interactionSource = source, indication = null, onClick = openModel)
                    .widthIn(max = 228.dp).heightIn(min = 48.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (sessionTitle != null) {
                            Text(
                                text = sessionTitle,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (model != null) LlmBrandBadge(resolveModelBrand(snapshot.models.catalog, activeRef), size = 14.dp, framed = false)
                                Text(
                                    text = model?.label ?: strings.get(R.string.chat_profile_unconfigured),
                                    modifier = Modifier.weight(1f, fill = false),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (model != null) LlmBrandBadge(resolveModelBrand(snapshot.models.catalog, activeRef), size = 18.dp, framed = false)
                                Text(model?.label ?: strings.get(R.string.chat_profile_unconfigured),
                                    modifier = Modifier.weight(1f, fill = false),
                                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(snapshot.persona.label ?: strings.get(R.string.reading_default_assistant),
                                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                }
            }
        },
        actions = {
            modeAction()
            MiuixChromeButton(R.drawable.ic_chat_new, strings.get(R.string.chat_new), enabled, false, newSession)
        },
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}

@Composable
private fun MiuixChromeButton(icon: Int, label: String, enabled: Boolean, showBadge: Boolean = false, click: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(Modifier.size(48.dp).hyperPressScale(enabled, source)
        .clickable(enabled = enabled, role = Role.Button, interactionSource = source, indication = null, onClick = click),
        contentAlignment = Alignment.Center) {
        val colors = MaterialTheme.colorScheme
        Surface(shape = CircleShape,
            color = if (colors.surface.luminance() < 0.5f) colors.surfaceContainerHigh.copy(alpha = 0.94f) else colors.surfaceContainerLowest.copy(alpha = 0.94f),
            border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.25f)), modifier = Modifier.size(40.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), label, Modifier.size(20.dp),
                    tint = colors.onSurface.copy(alpha = if (enabled) 1f else 0.38f))
            }
        }
        if (showBadge) {
            Surface(
                shape = CircleShape,
                color = colors.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 6.dp, end = 6.dp).size(8.dp),
            ) {}
        }
    }
}

@Composable
internal fun ChatAssistantLabel(modelLabel: String? = null) {
    val strings = uiStrings()
    val appName = strings.get(R.string.app_name)
    val label = if (modelLabel.isNullOrBlank()) appName
        else strings.get(R.string.chat_shell_assistant_model, appName, modelLabel)
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource(R.drawable.ic_theta_mark), null, Modifier.size(24.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun ChatComposerMode(mode: ApprovalMode, open: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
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
            .clip(CircleShape)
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
