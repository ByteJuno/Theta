package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.run.ChatGoal
import io.github.bytejuno.thetacore.plugin.DataSkill
import io.github.bytejuno.thetacore.sdk.SlashCommand
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

private data class CommandRow(
    val title: String, val description: String, val enabled: Boolean,
    val builtin: ComposerCommand? = null, val plugin: SlashCommand? = null, val skill: DataSkill? = null,
)

private enum class CommandDialog { GOAL, REPLACE, STATUS, COMPACT }

internal class ComposerCommands(
    val visible: Boolean, val intercept: Boolean, val canSubmit: Boolean,
    val trigger: () -> Unit, val submit: () -> Unit,
    val onKey: (KeyEvent) -> Boolean, val panel: @Composable (Modifier) -> Unit,
)

@Composable
internal fun rememberComposerCommands(
    snapshot: ChatUiSnapshot, actions: ChatUiActions, openModel: (() -> Unit)?, fullChat: Boolean, edit: Boolean, compact: Boolean,
): ComposerCommands {
    val strings = uiStrings()
    val prefix = strings.get(R.string.chat_shell_command_prefix)
    val focus = LocalFocusManager.current
    val state = snapshot.chat
    val text = snapshot.draft.text
    val input = remember(text) { parseComposerCommand(text) }
    val session = state.sessionId
    var dialogText by remember(session) { mutableStateOf("") }
    // Only a typed suggestion owns the draft. A menu action can run over arbitrary text.
    var dialogInput by remember(session) { mutableStateOf<CommandInput?>(null) }
    var manual by remember(session, text) { mutableStateOf(false) }
    var hidden by remember(session, text) { mutableStateOf(false) }
    var dialog by remember(session, state.chatGoal, state.interruptedGoal) { mutableStateOf<CommandDialog?>(null) }
    val query = if (manual) CommandInput("", "", false) else input
    val builtin = fullChat && session != null && state.archivedTask == null
    val exact = if (builtin) input?.name else null
    val rows = buildList {
        if (edit && query != null) {
            if (builtin) for (choice in ComposerCommand.entries) {
                val label = strings.get(choice.label)
                val match = if (query.separated || query.name != null) choice == query.name
                    else choice.startsWith(query.query) || label.contains(query.query, true)
                if (!match || (choice == ComposerCommand.STOP && !state.active && query.name != choice)) continue
                val goal = choice == ComposerCommand.GOAL
                val seed = if (goal) query.args else ""
                val available = choice.available(snapshot, actions, openModel != null) &&
                    (query.args.isEmpty() || goal && ChatGoal.isValidField(seed) && !state.active &&
                        !state.pending && !state.compacting && state.interruptedGoal == null && !state.goalNeedsRecovery())
                val description = when {
                    seed.length > ChatGoal.MAX_FIELD_LENGTH -> strings.get(R.string.command_goal_limit)
                    !ChatGoal.isValidField(seed) -> strings.get(R.string.goal_field_invalid)
                    !available -> strings.get(R.string.command_unavailable)
                    goal && seed.isNotEmpty() -> seed
                    goal && query.name == choice && state.chatGoal == null -> strings.get(R.string.command_goal_seed)
                    else -> label
                }
                add(CommandRow(prefix + choice.id, description, available, builtin = choice))
            }
            if ((!manual || text.isEmpty()) && !snapshot.recoveryMode) {
                val slash = prefix + text.trimStart().drop(1)
                matchSlashSuggestions(slash, snapshot.slashCommands).forEach { command ->
                    if (builtin && ComposerCommand.resolve(command.name) != null) return@forEach
                    val title = command.usageHint?.takeIf { it.isNotBlank() }?.let {
                        strings.get(R.string.sdk_v2_slash_command_usage, command.name, it)
                    } ?: strings.get(R.string.sdk_v2_slash_command_prefix, command.name)
                    add(CommandRow(title, command.description, !state.active && state.queued == null &&
                        snapshot.draft.images.isEmpty() && snapshot.draft.documents.isEmpty(), plugin = command))
                }
            }
            if (builtin && state.character == null && !snapshot.recoveryMode && !query.separated) {
                for (skill in snapshot.persona.skills) {
                    if (ComposerCommand.resolve(skill.name) != null) continue
                    if (skill.name.contains(query.query, true) || skill.id.contains(query.query, true))
                        add(CommandRow(prefix + skill.name, skill.id, true, skill = skill))
                }
            }
        }
    }
    val list = rememberLazyListState()
    var selected by remember(session, text, manual) { mutableIntStateOf(0) }
    LaunchedEffect(query, selected) { if (rows.isNotEmpty()) list.scrollToItem(selected.coerceIn(rows.indices)) }
    val picked = if (manual || exact == null) null else rows.firstOrNull { it.builtin == exact }
    val intercept = exact != null || (builtin && input != null && !hidden &&
        (manual || input.query.isEmpty() || (rows.any { it.plugin == null } && rows.none { it.plugin != null })))
    val show = !hidden && query != null && edit && dialog == null && (rows.isNotEmpty() || intercept)
    fun dismissPanel() {
        manual = false
        hidden = input != null
    }
    fun choose(row: CommandRow) {
        if (!row.enabled || !actions.commandCurrent(text)) return
        val command = row.builtin
        val keepDraft = manual
        if (keepDraft) dismissPanel()
        if (command == ComposerCommand.GOAL || command == ComposerCommand.COMPACT) {
            dialogText = text
            dialogInput = input.takeUnless { keepDraft }
        }
        if (command == ComposerCommand.GOAL) {
            dialog = if (!dialogInput?.args.isNullOrEmpty() && state.chatGoal != null) CommandDialog.REPLACE
                else CommandDialog.GOAL
            focus.clearFocus()
        } else if (command != null) {
            focus.clearFocus()
            if (command != ComposerCommand.COMPACT && !keepDraft) actions.edit("")
            when (command) {
                ComposerCommand.GOAL -> Unit
                ComposerCommand.STATUS -> dialog = CommandDialog.STATUS
                ComposerCommand.COMPACT -> dialog = CommandDialog.COMPACT
                ComposerCommand.MODEL -> openModel?.invoke()
                ComposerCommand.TERMINAL -> actions.openTerminal?.invoke()
                ComposerCommand.BROWSER -> actions.openBrowser?.invoke()
                ComposerCommand.EXPORT -> session?.let(actions.exportSession)
                ComposerCommand.SKILLS -> actions.openSkills?.invoke()
                ComposerCommand.NEW -> actions.newSession()
                ComposerCommand.MEMORY -> actions.memory()
                ComposerCommand.SETTINGS -> actions.settings()
                ComposerCommand.STOP -> actions.stop()
            }
        } else if (row.plugin != null) {
            if (row.plugin.usageHint.isNullOrBlank() || !input?.args.isNullOrEmpty()) {
                focus.clearFocus()
                actions.runSlashCommand(row.plugin, input?.args.orEmpty())
            } else actions.edit(buildSlashDraftText(row.plugin))
        } else if (row.skill != null) {
            actions.edit(strings.get(R.string.command_skill, row.skill.id) + ' ' + if (keepDraft) text else "")
        }
    }
    val dismiss = { dialog = null }
    LaunchedEffect(text, dialog, state.canCompactContext) {
        if (dialog == CommandDialog.COMPACT && !state.canCompactContext) dismiss()
        if (dialog != CommandDialog.STATUS && text != dialogText) dismiss()
    }
    when (dialog) {
        CommandDialog.REPLACE -> ThetaConfirmDialog(title = strings.get(R.string.command_goal_replace),
            message = strings.get(R.string.command_goal_warning, state.chatGoal?.objective.orEmpty()),
            confirmLabel = strings.get(R.string.command_goal_replace_edit), dismissLabel = strings.get(R.string.cancel),
            destructive = false, onConfirm = { dialog = CommandDialog.GOAL }, onDismiss = dismiss)
        CommandDialog.GOAL -> {
            val seed = dialogInput?.args.orEmpty()
            val current = if (seed.isEmpty()) state else state.copy(chatGoal = null)
            fun save(goal: ChatGoal?, run: Boolean) {
                if (text != dialogText || !actions.commandCurrent(dialogText)) return
                if (goal != null && actions.saveCommandGoal != null) {
                    actions.saveCommandGoal.invoke(goal, run, dialogText.takeIf { dialogInput != null })
                } else {
                    actions.saveGoal?.invoke(goal)
                    if (dialogInput != null) actions.edit("")
                }
            }
            GoalSheet(current, { save(it, false) }, actions.runGoal, actions.stop, actions.resolveGoal,
                initialObjective = seed, saveAndRun = actions.saveCommandGoal?.let { { goal -> save(goal, true) } }, close = dismiss)
        }
        CommandDialog.COMPACT -> ThetaConfirmDialog(title = strings.get(R.string.chat_context_compact_action),
            message = strings.get(R.string.command_compact_hint), confirmLabel = strings.get(R.string.chat_context_compact_action),
            dismissLabel = strings.get(R.string.cancel), destructive = false, onConfirm = {
                dismiss()
                if (actions.commandCurrent(dialogText) && state.canCompactContext) {
                    if (dialogInput != null) actions.edit("")
                    actions.compactContext()
                }
            }, onDismiss = dismiss)
        CommandDialog.STATUS -> ChatContextSheet(state, actions, state.contextStats,
            snapshot.contextWindow, state.canCompactContext, close = dismiss)
        null -> Unit
    }
    return ComposerCommands(
        visible = show, intercept = intercept, canSubmit = picked?.enabled == true,
        // Opening the picker is navigation, not an edit. Even an empty draft stays untouched.
        trigger = { hidden = false; manual = true },
        submit = { picked?.let(::choose) },
        onKey = { event ->
            if (!show || event.type != KeyEventType.KeyDown || event.isShiftPressed) false else when (event.key) {
                Key.Escape -> { dismissPanel(); true }
                Key.DirectionDown, Key.DirectionUp -> {
                    if (rows.isNotEmpty()) selected = (selected + if (event.key == Key.DirectionDown) 1 else rows.size - 1) % rows.size
                    true
                }
                Key.Enter, Key.Tab -> { rows.getOrNull(selected)?.let(::choose); true }
                else -> false
            }
        },
        panel = { modifier ->
            if (show) ComposerPanel(MaterialTheme.colorScheme.surfaceContainerHigh, 16.dp, modifier) {
                val title = strings.get(R.string.chat_shell_commands)
                val colors = MaterialTheme.colorScheme
                Column(Modifier.fillMaxWidth().heightIn(max = if (compact) 136.dp else 228.dp)) {
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        ThetaIconButton(onClick = ::dismissPanel, modifier = Modifier.size(40.dp)) {
                            Icon(thetaIconPainter(R.drawable.ic_floating_close), strings.get(R.string.composer_hide_commands),
                                Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                    LazyColumn(Modifier.fillMaxWidth().semantics { paneTitle = title }, state = list,
                        contentPadding = PaddingValues(vertical = 4.dp)) {
                        if (rows.isEmpty()) item {
                            Text(strings.get(R.string.command_no_match), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                        }
                        items(rows.size) { i ->
                            val row = rows[i]
                            val group = when {
                                row.plugin != null && rows.getOrNull(i - 1)?.plugin == null -> R.string.command_plugins
                                row.skill != null && rows.getOrNull(i - 1)?.skill == null -> R.string.command_skills
                                else -> null
                            }
                            if (group != null) Text(strings.get(group), Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp).clip(thetaShape(Corner.TILE))
                                .background(if (i == selected) colors.primary.copy(alpha = 0.09f) else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable(enabled = row.enabled, role = Role.Button) { choose(row) }
                                .heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(row.title, Modifier.weight(0.42f), style = MaterialTheme.typography.labelLarge,
                                    color = if (row.enabled) colors.primary else colors.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(row.description, Modifier.weight(0.58f), style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
    )
}
