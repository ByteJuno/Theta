package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.LlmBrandBadge
import io.github.bytejuno.thetacore.provider.resolveModelBrand
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaBrandMark
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.uiStrings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MiuixChatTopBar(snapshot: ChatUiSnapshot, enabled: Boolean, openDrawer: () -> Unit,
    openModel: () -> Unit, newSession: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val activeRef = snapshot.models.catalog.bindings.activeChatModelRef
    val model = snapshot.models.catalog.availableChatModel()
    val modelLabel = model?.label ?: strings.get(if (snapshot.models.loading) R.string.chat_models_loading else R.string.chat_profile_unconfigured)
    val otherRunning = snapshot.chat.activeSessionIds.any { it != snapshot.chat.sessionId }
    val sessionTitle = snapshot.chat.character?.card?.name ?: snapshot.chat.takeIf { it.messages.isNotEmpty() }?.let { chat ->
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
            val enabledModel = !snapshot.models.loading && !snapshot.models.saving && !snapshot.persona.busy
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
                                    text = modelLabel,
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
                                Text(modelLabel,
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
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp)
                    .size(10.dp)
                    .background(LocalThetaThemeTokens.current.canvas, CircleShape)
                    .padding(1.5.dp)
                    .background(colors.primary, CircleShape),
            )
        }
    }
}

internal val LocalStoryName = androidx.compose.runtime.compositionLocalOf<String?> { null }

@Composable
internal fun ChatAssistantLabel(modelLabel: String? = null) {
    val strings = uiStrings()
    val storyName = LocalStoryName.current
    val appName = storyName ?: strings.get(R.string.app_name)
    val label = if (modelLabel.isNullOrBlank()) appName
        else strings.get(R.string.chat_shell_assistant_model, appName, modelLabel)
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (storyName == null) ThetaBrandMark(Modifier.size(18.dp))
        else StoryAvatar(storyName, LocalStoryPortrait.current, Modifier.size(18.dp), small = true)
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant.copy(alpha = 0.78f),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
