package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.ThetaAccessoryButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.provider.LlmBrandBadge
import io.github.bytejuno.thetacore.provider.availableChatModel
import io.github.bytejuno.thetacore.provider.resolveModelBrand
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaMascot
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.NewMessage
import top.yukonga.miuix.kmp.icon.symbol.Sidebar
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
        ThetaAccessoryButton(onClick = onClick, enabled = enabled) {
            Icon(thetaIconPainter(R.drawable.ic_chat_new), description, Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .38f))
        }
    }
}

internal fun chatTopBarRoleTitle(snapshot: ChatUiSnapshot, defaultName: String): String =
    snapshot.chat.character?.card?.name?.takeIf { it.isNotBlank() }
        ?: snapshot.persona.label?.takeIf { it.isNotBlank() }
        ?: defaultName

@Composable
internal fun BoxScope.BackgroundChatBadge(state: ChatState) {
    val count = state.runningSessionIds.count { it != state.sessionId }
    if (count == 0) return
    val colors = MaterialTheme.colorScheme
    val description = uiStrings().get(R.string.chat_top_running_other, count)
    val tokens = LocalThetaThemeTokens.current
    Box(
        Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 2.dp)
            .background(if (tokens.hyper) tokens.canvas else colors.surfaceContainerLow, CircleShape)
            .padding(1.5.dp).background(colors.primary, CircleShape)
            .sizeIn(minWidth = 10.dp, minHeight = 10.dp)
            .clearAndSetSemantics { stateDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (count > 1) Text(
            if (count > 99) uiStrings().get(R.string.subagents_many) else count.toString(),
            Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelSmall,
            color = colors.onPrimary, maxLines = 1,
        )
    }
}

@Composable
internal fun MiuixChatTopBar(
    snapshot: ChatUiSnapshot,
    actions: ChatUiActions,
    openDrawer: () -> Unit,
    openModel: () -> Unit,
    backdrop: Backdrop? = null,
    sidebarDockedOpen: Boolean = false,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val activeRef = snapshot.models.catalog.bindings.activeChatModelRef
    val model = snapshot.models.catalog.availableChatModel()
    val modelLabel = snapshot.remote?.label ?: model?.label ?: strings.get(if (snapshot.models.loading) R.string.chat_models_loading else R.string.chat_profile_unconfigured)
    val roleTitle = snapshot.remote?.state?.title?.takeIf { it.isNotBlank() } ?: chatTopBarRoleTitle(snapshot, strings.get(R.string.app_name))
    Row(
        modifier = Modifier
            .chatHeaderRow()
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
            if (!sidebarDockedOpen && snapshot.remote == null) BackgroundChatBadge(snapshot.chat)
        }
        // Muse-style minimal floating title: role on top (defaulting to Theta), smaller model below.
        Box(
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val source = remember { MutableInteractionSource() }
            val enabledModel = snapshot.remote != null || (!snapshot.models.loading && !snapshot.models.saving && !snapshot.persona.busy)
            Row(
                modifier = Modifier
                    .thetaPress(enabledModel, source)
                    .clickable(enabled = enabledModel, role = Role.Button, interactionSource = source, indication = null, onClick = openModel)
                    .widthIn(max = 228.dp)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(
                    Modifier.weight(1f, fill = false),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = roleTitle,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (snapshot.remote == null && model != null) LlmBrandBadge(resolveModelBrand(snapshot.models.catalog, activeRef), size = 12.dp, framed = false)
                        Text(
                            text = modelLabel,
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                    contentDescription = null,
                    modifier = Modifier.size(11.dp),
                    tint = colors.onSurfaceVariant.copy(alpha = 0.68f),
                )
            }
        }
        ChatTopBarActions(snapshot, actions, backdrop)
    }
}

@Composable
internal fun ChatTopBarActions(snapshot: ChatUiSnapshot, actions: ChatUiActions, backdrop: Backdrop? = null) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val open = LocalOpenInspector.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (hyper) 6.dp else 0.dp)) {
        if (snapshot.remote == null || snapshot.remote.create != null) {
            NewConversationButton(snapshot.remote != null || chatShellSessionEnabled(snapshot), strings.get(R.string.chat_new), backdrop, actions.newSession)
        }
        if (open != null) {
            val counts = rememberBoardCounts(snapshot.chat.sessionId, actions.subagentReports)
            val status = counts.description()
            val icon: @Composable () -> Unit = {
                Icon(
                    painter = painterResource(R.drawable.ic_chat_inspector),
                    contentDescription = strings.get(R.string.inspector_title),
                    modifier = Modifier.size(if (hyper) 24.dp else 22.dp)
                        .semantics { if (counts.active > 0) stateDescription = status },
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Box(contentAlignment = Alignment.Center) {
                if (hyper) GlassIconButton(onClick = open, backdrop = backdrop) { icon() }
                else ThetaAccessoryButton(onClick = open) { icon() }
                if (counts.active > 0) {
                    Badge(Modifier.align(Alignment.TopEnd).clearAndSetSemantics {},
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary) {
                        Text(if (counts.active > 99) strings.get(R.string.subagents_many) else counts.active.toString())
                    }
                }
            }
        }
    }
}

// The current model is already in the toolbar. Keep attribution on replies from other models.
internal fun ChatUiSnapshot.historicalModel(index: Int): String? {
    val recorded = chat.replyModel(index) ?: return null
    val current = models.catalog.availableChatModel()
    return recorded.takeUnless { it == current?.modelId || it == current?.label }
}

internal val LocalStoryName = androidx.compose.runtime.compositionLocalOf<String?> { null }

@Composable
internal fun ChatAssistantLabel(modelLabel: String? = null, active: Boolean = false) {
    val strings = uiStrings()
    val storyName = LocalStoryName.current
    if (!active && storyName == null && modelLabel.isNullOrBlank()) return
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
