package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.LlmBrandBadge
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.resolveModelBrand
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaMascot
import io.github.bytejuno.thetacore.ui.theme.ThetaOverlayLayer
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.rememberThetaSymbolVector
import io.github.bytejuno.thetacore.ui.theme.thetaOpaquePopupVisuals
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.NewMessage
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Sidebar
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
internal fun NewConversationButton(
    enabled: Boolean,
    description: String,
    backdrop: Backdrop? = null,
    onClick: () -> Unit,
) {
    if (LocalThetaThemeTokens.current.hyper) {
        GlassIconButton(
            onClick = { if (enabled) onClick() },
            backdrop = backdrop,
            size = GlassTopAppBarDefaults.ButtonSize,
            modifier = if (enabled) Modifier else Modifier.semantics { disabled() },
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.NewMessage),
                contentDescription = description,
                modifier = Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .38f),
            )
        }
    } else {
        FilledTonalIconButton(onClick = onClick, enabled = enabled) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_chat_new), description, Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun MiuixChatTopBar(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    enabled: Boolean,
    openDrawer: () -> Unit,
    openModel: () -> Unit,
    newSession: () -> Unit,
    backdrop: Backdrop? = null,
    sidebarDockedOpen: Boolean = false,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val activeRef = snapshot.models.catalog.bindings.activeChatModelRef
    val model = snapshot.models.catalog.availableChatModel()
    val modelLabel = model?.label ?: strings.get(if (snapshot.models.loading) R.string.chat_models_loading else R.string.chat_profile_unconfigured)
    val otherRunning = !sidebarDockedOpen && snapshot.chat.activeSessionIds.any { it != snapshot.chat.sessionId }
    val sessionTitle = snapshot.chat.character?.card?.name ?: snapshot.chat.takeIf { it.messages.isNotEmpty() }?.let { chat ->
        chat.sessions.firstOrNull { it.sessionId == chat.sessionId }?.title?.takeIf { it.isNotBlank() }
    }
    var showMenu by remember { mutableStateOf(false) }
    var archive by remember(snapshot.chat.sessionId) { mutableStateOf(false) }
    var trail by remember(snapshot.chat.sessionId) { mutableStateOf(false) }
    if (trail) TaskTrailSheet(snapshot.chat.taskTrail) { trail = false }
    if (archive) ReplyArchiveSheet(snapshot.chat, actions) { archive = false }
    val archiveVec = rememberThetaSymbolVector(MiuixIcons.Symbol.ListView)
    val moreAnchor = rememberGlassPopupAnchor()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .padding(horizontal = GlassTopAppBarDefaults.HorizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            GlassIconButton(
                onClick = openDrawer,
                backdrop = backdrop,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Sidebar),
                    contentDescription = strings.get(if (sidebarDockedOpen) R.string.chat_collapse_drawer else R.string.chat_open_drawer),
                    modifier = Modifier.size(26.dp),
                    tint = colors.onSurface,
                )
            }
            if (otherRunning) {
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
        // Subtle frosted pill when starting a fresh chat; clean floating title inside active conversations.
        Box(
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val source = remember { MutableInteractionSource() }
            val enabledModel = !snapshot.models.loading && !snapshot.models.saving && !snapshot.persona.busy
            val isDark = colors.surface.luminance() < 0.5f
            val emptyChatPill = if (sessionTitle == null) {
                val pillCorner = io.github.bytejuno.thetacore.ui.theme.thetaCorner(io.github.bytejuno.thetacore.ui.theme.Corner.DOCK)
                Modifier
                    .squircleSurface(
                        color = if (isDark) colors.surfaceContainerHigh.copy(alpha = 0.55f) else colors.surfaceContainerLowest.copy(alpha = 0.72f),
                        cornerRadius = pillCorner,
                    )
                    .squircleBorder(
                        0.5.dp,
                        colors.outlineVariant.copy(alpha = if (isDark) 0.22f else 0.18f),
                        cornerRadius = pillCorner,
                    )
            } else Modifier
            Row(
                modifier = Modifier
                    .hyperPressScale(enabledModel, source)
                    .then(emptyChatPill)
                    .clickable(enabled = enabledModel, role = Role.Button, interactionSource = source, indication = null, onClick = openModel)
                    .widthIn(max = 228.dp)
                    .heightIn(min = 44.dp)
                    .padding(horizontal = if (sessionTitle == null) 12.dp else 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (sessionTitle != null) {
                        Text(
                            text = sessionTitle,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onSurface,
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
                            if (model != null) LlmBrandBadge(resolveModelBrand(snapshot.models.catalog, activeRef), size = 16.dp, framed = false)
                            Text(
                                text = modelLabel,
                                modifier = Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = snapshot.persona.label ?: strings.get(R.string.reading_default_assistant),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = colors.onSurfaceVariant.copy(alpha = 0.72f),
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            NewConversationButton(enabled, strings.get(R.string.chat_new), backdrop, newSession)
            GlassIconButton(
                onClick = { showMenu = true },
                backdrop = backdrop,
                modifier = Modifier.glassPopupAnchor(
                    anchor = moreAnchor,
                    cornerRadius = GlassTopAppBarDefaults.ButtonSize / 2,
                    floating = true,
                ),
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                    contentDescription = strings.get(R.string.chat_top_more_actions),
                    modifier = Modifier.size(26.dp).glassPopupAnchorContent(moreAnchor),
                    tint = colors.onSurface,
                )
            }
        }
    }

    // Keep popup mounted so morph-back animation runs smoothly.
    val newMsgVec = rememberThetaSymbolVector(MiuixIcons.Symbol.NewMessage)
    val modelVec = rememberThetaSymbolVector(MiuixIcons.Symbol.Edit)
    val workspaceVec = rememberThetaSymbolVector(MiuixIcons.Symbol.Folder)
    val settingsVec = rememberThetaSymbolVector(MiuixIcons.Symbol.Settings)
    val popupVisuals = thetaOpaquePopupVisuals(colors, isDark)
    ThetaOverlayLayer {
        GlassTransformPopup(
            show = showMenu,
            onDismissRequest = { showMenu = false },
            anchor = moreAnchor,
            backdrop = null,
            visuals = popupVisuals,
            anchorContent = {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = colors.onSurface,
                )
            },
        ) {
            GlassPopupItem(
                text = strings.get(R.string.chat_new),
                icon = newMsgVec,
                enabled = enabled,
                onClick = { showMenu = false; newSession() },
            )
            GlassPopupItem(
                text = strings.get(R.string.drawer_models),
                icon = modelVec,
                onClick = { showMenu = false; openModel() },
            )
            if (snapshot.chat.taskTrail.isNotEmpty()) GlassPopupItem(
                text = strings.get(R.string.task_history_title), icon = archiveVec,
                onClick = { showMenu = false; trail = true },
            )
            if (snapshot.chat.hasReplyArchive) GlassPopupItem(
                text = strings.get(R.string.chat_reply_archive),
                icon = archiveVec,
                onClick = { showMenu = false; archive = true },
            )
            GlassPopupItem(
                text = strings.get(R.string.drawer_workspace),
                icon = workspaceVec,
                onClick = { showMenu = false; actions.workspace() },
            )
            GlassPopupItem(
                text = strings.get(R.string.chat_settings),
                icon = settingsVec,
                onClick = { showMenu = false; actions.settings() },
            )
        }
    }
}

internal val LocalStoryName = androidx.compose.runtime.compositionLocalOf<String?> { null }

@Composable
internal fun ChatAssistantLabel(modelLabel: String? = null, active: Boolean = false) {
    val strings = uiStrings()
    val storyName = LocalStoryName.current
    val appName = storyName ?: strings.get(R.string.app_name)
    val label = if (modelLabel.isNullOrBlank()) appName
        else strings.get(R.string.chat_shell_assistant_model, appName, modelLabel)
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (storyName == null) ThetaMascot(Modifier.size(20.dp), active = active)
        else StoryAvatar(storyName, LocalStoryPortrait.current, Modifier.size(18.dp), small = true)
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant.copy(alpha = 0.78f),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
