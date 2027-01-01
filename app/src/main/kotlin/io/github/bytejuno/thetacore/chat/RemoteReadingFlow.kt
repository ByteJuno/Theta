package io.github.bytejuno.thetacore.chat

import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.launch

// Surviving requests must keep their form state when an earlier approval disappears.
internal inline fun <T> remoteItemKeys(group: Char, items: List<T>, id: (T) -> String): List<String> {
    val counts = mutableMapOf<String, Int>()
    return items.map {
        val value = id(it)
        val ordinal = counts.getOrDefault(value, 0)
        counts[value] = ordinal + 1
        group.toString() + ordinal + ':' + value
    }
}

internal data class RemoteTimelineRow(
    val key: String, val index: Int, val tools: Int = 0, val thoughts: Int = 0, val failures: Int = 0,
) {
    val summary get() = tools + thoughts > 0
}

// Preserve lazy rendering, message indices and duplicate provider IDs. A status notice is
// always displayed separately, and the next user's answer never closes an earlier turn.
internal fun remoteTimeline(messages: List<RemoteChatItem>, expanded: Set<String>, running: Boolean = false): List<RemoteTimelineRow> {
    val keys = remoteItemKeys('m', messages) { it.id }
    val answered = BooleanArray(messages.size)
    var reply = false
    for (i in messages.indices.reversed()) {
        val item = messages[i]
        if (item.kind == RemoteChatKind.USER) reply = false
        if (item.kind == RemoteChatKind.ASSISTANT && item.text.isNotBlank()) reply = true
        answered[i] = reply
    }
    return buildList {
        var i = 0
        while (i < messages.size) {
            val first = i
            var tools = 0
            var failures = 0
            while (i < messages.size) {
                val item = messages[i]
                when (item.kind) {
                    RemoteChatKind.REASONING -> Unit
                    RemoteChatKind.TOOL -> {
                        // A provider may emit a plan with no status next to completed
                        // commands. Keep that step visible without pinning the whole group.
                        when (item.toolState) {
                            RemoteToolState.FAILED -> failures++
                            RemoteToolState.SUCCEEDED -> Unit
                            // Some providers omit a terminal tool state even after the assistant
                            // has replied. Fold that settled history into the same summary, but
                            // leave it visible while the session is running or has no reply.
                            RemoteToolState.UNKNOWN -> if (running || !answered[i]) break
                            RemoteToolState.RUNNING -> break
                        }
                        tools++
                    }
                    else -> break
                }
                i++
            }
            if (i == first) {
                i++
            } else if (answered[first] && (tools > 0 || i - first > 1)) {
                val key = 'g' + keys[first]
                add(RemoteTimelineRow(key, first, tools, i - first - tools, failures))
                if (key !in expanded) continue
            }
            for (index in first until i) {
                // A lone thought already has a one-line disclosure. Reset it once on reply.
                val thought = messages[index].kind == RemoteChatKind.REASONING
                val key = if (thought && answered[index]) 'r' + keys[index] else keys[index]
                add(RemoteTimelineRow(key, index))
            }
        }
    }
}

internal val RemoteConversation.hasStatusRow: Boolean
    get() = loading || running || notice.isNotBlank() || readOnly

internal fun List<RemoteTimelineRow>.scrollTarget(message: Int?, hasStatus: Boolean): Int =
    if (message == null) size + 1 + (if (hasStatus) 1 else 0)
    else indexOfFirst { it.index == message } + 1

@Composable
internal fun ColumnScope.RemoteReadingFlow(
    snapshot: ChatUiSnapshot, actions: ChatUiActions, remote: RemotePresentation,
    listModifier: Modifier, padding: PaddingValues,
) {
    val strings = uiStrings()
    val state = remote.state
    val list = remote.scroll
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val tail = remember { ChatTailAnchor { focus.clearFocus() } }
    val time = remember { mutableStateOf<Long?>(null) }
    val approvalKeys = remember(state.approvals) { remoteItemKeys('a', state.approvals) { it.id } }
    LaunchedEffect(list) {
        snapshotFlow { !list.canScrollForward && !list.isScrollInProgress }.collect { if (it) tail.following = true }
    }
    LaunchedEffect(state.messages.lastOrNull(), state.messages.size, state.approvals.size,
        state.loading, state.running, padding.calculateBottomPadding(), state.error, remote.error) {
        withFrameNanos { }
        if (tail.following && !list.isScrollInProgress) list.revealChatTail()
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        CompositionLocalProvider(LocalOnChatItemExpand provides { tail.following = false }) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().nestedScroll(tail).then(listModifier),
                state = list, contentPadding = padding, horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Keep the header index stable across pagination and refresh.
                item(key = -1) {
                    if (remote.older != null) ThetaTextButton(onClick = remote.older) { Text(strings.get(R.string.chat_older)) }
                    else Spacer(Modifier.height(2.dp))
                }
                items(remote.rows, key = { it.key }) { row ->
                    val index = row.index
                    val item = state.messages[index]
                    Column(Modifier.widthIn(max = ReadingColumnWidth).fillMaxWidth()) {
                        if (row.summary) {
                            val failed = row.failures > 0
                            WorkSummaryRow(
                                if (failed) strings.get(R.string.timeline_issues, row.failures, row.tools)
                                else workSummary(row.tools, row.thoughts),
                                if (failed) R.drawable.ic_chat_task else R.drawable.ic_chat_check,
                                row.key in remote.expanded,
                            ) { remote.toggle(row.key) }
                        } else when (item.kind) {
                            RemoteChatKind.USER, RemoteChatKind.ASSISTANT -> {
                                val msg = remember(item.kind, item.text) {
                                    message(if (item.kind == RemoteChatKind.USER) Role.USER else Role.ASSISTANT, textPart(item.text))
                                }
                                ChatMessage(msg, snapshot, actions, showAssistantLabel = false, messageIndex = index,
                                    timeSelection = time, showReplyActions = !(state.running && index == state.messages.lastIndex))
                            }
                            RemoteChatKind.TOOL -> RemoteTool(item)
                            RemoteChatKind.REASONING -> ChatReasoning(item.text)
                            RemoteChatKind.NOTICE -> Text(item.text, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (state.hasStatusRow) item(key = -2) {
                    val status = when {
                        state.loading -> strings.get(R.string.external_sessions_loading)
                        state.readOnly -> strings.get(R.string.remote_read_only)
                        state.running -> strings.get(R.string.chat_running)
                        else -> ""
                    }
                    Text(listOf(status, state.notice).filter(String::isNotBlank).joinToString(strings.get(R.string.remote_separator)),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                itemsIndexed(state.approvals, key = { i, _ -> approvalKeys[i] }) { _, request ->
                    RemoteApprovalCard(request, remote)
                }
                val error = remote.error ?: state.error
                if (error.isNotBlank()) item(key = -3) {
                    Column(Modifier.widthIn(max = ReadingColumnWidth).fillMaxWidth()) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        remote.refresh?.let { refresh ->
                            ThetaTextButton(onClick = refresh) { Text(strings.get(R.string.external_sessions_refresh)) }
                        }
                    }
                }
                item(key = -4) { Spacer(Modifier.height(8.dp)) }
            }
        }
        if (!tail.following && list.canScrollForward) {
            ThetaSecondaryButton(onClick = {
                scope.launch { tail.following = true; list.revealChatTail(animated = true) }
            }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = padding.calculateBottomPadding() + 8.dp)) {
                Text(strings.get(R.string.chat_nav_jump_bottom))
            }
        }
    }
}

@Composable
private fun RemoteTool(item: RemoteChatItem) {
    var expanded by remember { mutableStateOf(false) }
    val state = when (item.toolState) {
        RemoteToolState.RUNNING -> R.string.chat_tool_running
        RemoteToolState.FAILED -> R.string.chat_tool_failed
        RemoteToolState.SUCCEEDED -> R.string.chat_tool_complete
        RemoteToolState.UNKNOWN -> R.string.chat_tool_unknown
    }
    val title = item.title.ifBlank { item.text }.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        ?: uiStrings().get(R.string.timeline_tool, 1)
    ToolDisclosureRow(title, state, expanded) { expanded = !expanded }
    ThetaExpandable(expanded) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (item.title.isNotBlank() && item.title != title && item.title != item.text && item.title != item.detail) {
                ToolRawDetail(item.title, arguments = true)
            }
            if (item.text.isNotBlank()) ToolRawDetail(item.text, arguments = true)
            if (item.detail.isNotBlank() && item.detail != item.text) ToolRawDetail(item.detail)
            item.inspect?.let { inspect ->
                ThetaTextButton(onClick = inspect) { Text(uiStrings().get(R.string.chat_tool_details)) }
            }
        }
    }
}

@Composable
private fun RemoteApprovalCard(request: RemoteApproval, remote: RemotePresentation) {
    val strings = uiStrings()
    val enabled = remote.state.writable()
    val answers = remember(request.id, request.questions) { mutableStateMapOf<String, List<String>>() }
    val freeText = remember(request.id, request.questions) { mutableStateMapOf<String, String>() }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.widthIn(max = ReadingColumnWidth).fillMaxWidth()
        .background(colors.surfaceContainerHigh, thetaShape(Corner.TILE)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.get(R.string.chat_tool_approval), color = colors.primary, style = MaterialTheme.typography.labelLarge)
        Text(request.title, style = MaterialTheme.typography.titleMedium)
        if (request.detail.isNotBlank()) SelectionContainer { Text(request.detail, style = MaterialTheme.typography.bodyMedium) }
        for (q in request.questions) {
            Text(q.prompt)
            for ((index, label) in q.options.withIndex()) {
                val selected = answers[q.id].orEmpty()
                ThetaFilterChip(label in selected, {
                    answers[q.id] = when {
                        label in selected -> selected - label
                        q.multiple -> selected + label
                        else -> listOf(label)
                    }
                    if (!q.multiple) freeText.remove(q.id)
                }, label, enabled = enabled)
                q.descriptions.getOrNull(index)?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            ThetaTextField(freeText[q.id].orEmpty(), {
                freeText[q.id] = it
                if (!q.multiple && it.isNotBlank()) answers.remove(q.id)
            }, modifier = Modifier.fillMaxWidth(), enabled = enabled)
        }
        val payload = request.questions.associate { q ->
            q.id to (answers[q.id].orEmpty() + listOfNotNull(freeText[q.id]?.trim()?.takeIf(String::isNotEmpty)))
        }
        ThetaActionGroup {
            request.choices.forEach { choice ->
                val allow = enabled && (choice.reject || payload.values.all { it.isNotEmpty() })
                val click = { remote.respond(request, choice, if (choice.reject) emptyMap() else payload) }
                val label = choice.label.ifBlank { strings.get(R.string.remote_answer) }
                when {
                    choice.reject -> ThetaTextButton(onClick = click, enabled = allow, contentColor = colors.error) { Text(label) }
                    choice.primary -> ThetaPrimaryButton(onClick = click, enabled = allow) { Text(label) }
                    else -> ThetaSecondaryButton(onClick = click, enabled = allow) { Text(label) }
                }
            }
        }
    }
}

@Composable
internal fun RemoteShortcuts(remote: RemotePresentation) {
    if (remote.shortcuts.isEmpty()) return
    val open = LocalOpenInspector.current ?: return
    ThetaAccessoryButton(onClick = open) {
        Icon(thetaIconPainter(R.drawable.ic_chat_attach),
            uiStrings().get(R.string.session_more), Modifier.size(20.dp))
    }
}

private fun RemoteActionIcon.drawable(): Int = when (this) {
    RemoteActionIcon.SESSIONS -> R.drawable.ic_session_groups
    RemoteActionIcon.FILES -> R.drawable.ic_chat_file
    RemoteActionIcon.CHANGES -> R.drawable.ic_chat_task
    RemoteActionIcon.DESKTOP -> R.drawable.ic_settings_device
    RemoteActionIcon.TERMINAL -> R.drawable.ic_theta_terminal
    RemoteActionIcon.WEB -> R.drawable.ic_settings_language
    RemoteActionIcon.DELIVERY -> R.drawable.ic_chat_send
    RemoteActionIcon.DRAFTS -> R.drawable.ic_chat_edit
    RemoteActionIcon.SCHEDULE -> R.drawable.ic_settings_automation
    RemoteActionIcon.CLEAR -> R.drawable.ic_floating_close
    RemoteActionIcon.MORE -> R.drawable.ic_session_more
}

@Composable
private fun RemoteInspectorAction(icon: Int, label: String, action: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(thetaShape(Corner.CONTROL)).clickable(onClick = action)
        .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(thetaIconPainter(icon), null, Modifier.size(21.dp), tint = colors.onSurfaceVariant)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun RemoteInspector(remote: RemotePresentation, close: () -> Unit) {
    val state = remote.state
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    fun run(action: () -> Unit) { close(); action() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(remote.label, style = MaterialTheme.typography.titleSmall, color = colors.primary)
                    state.details.filter(String::isNotBlank).forEach {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (state.readOnly) Text(strings.get(R.string.remote_read_only), style = MaterialTheme.typography.labelMedium)
                }
                remote.refresh?.let { refresh ->
                    ThetaIconButton(onClick = { run(refresh) }, modifier = Modifier.size(48.dp)) {
                        Icon(thetaIconPainter(R.drawable.ic_chat_refresh), strings.get(R.string.external_sessions_refresh),
                            Modifier.size(20.dp))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (state.approvals.isNotEmpty()) item {
            ThetaTextButton(onClick = { run { remote.jump(null) } }) {
                Text(strings.get(R.string.chat_tool_approval), color = colors.error)
            }
        }
        remote.configure?.let { configure ->
            item { RemoteInspectorAction(R.drawable.ic_drawer_settings, strings.get(R.string.remote_settings)) { run(configure) } }
        }
        items(remote.shortcuts) { action ->
            RemoteInspectorAction(action.icon.drawable(), action.label) { run(action.invoke) }
        }
        if (state.messages.any { it.kind == RemoteChatKind.USER }) {
            item {
                ThetaDivider(Modifier.padding(vertical = 10.dp))
                Text(strings.get(R.string.remote_outline), Modifier.padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            }
            state.messages.forEachIndexed { index, message ->
                if (message.kind == RemoteChatKind.USER) item {
                    Text(message.text, Modifier.fillMaxWidth().clip(thetaShape(Corner.CONTROL))
                        .clickable { run { remote.jump(index) } }.heightIn(min = 48.dp)
                        .padding(horizontal = 8.dp, vertical = 12.dp), style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
