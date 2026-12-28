package io.github.bytejuno.thetacore.terminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.TerminalSessionInfo
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

internal enum class TerminalFilter(val label: Int) {
    ALL(R.string.console_all), RUNNING(R.string.console_active), FINISHED(R.string.console_done),
}

internal fun List<TerminalSessionInfo>.matchingSessions(query: String, filter: TerminalFilter): List<TerminalSessionInfo> {
    val terms = query.trim().split(' ', '\t', '\n', '　').filter(String::isNotEmpty)
    return filter { row ->
        (filter == TerminalFilter.ALL || row.running == (filter == TerminalFilter.RUNNING)) &&
            terms.all { word ->
                row.label.orEmpty().contains(word, true) || row.sessionId.contains(word, true) ||
                    row.workingDirectory.contains(word, true) || row.mode.name.contains(word, true)
            }
    }
}

internal fun UiStrings.terminalModeLabel(mode: TerminalMode): String = get(
    when (mode) {
        TerminalMode.SHELL -> R.string.console_shell
        TerminalMode.LINUX -> R.string.console_linux
        TerminalMode.ROOT -> R.string.tool_rules_risk_root
        TerminalMode.SHIZUKU -> R.string.plugin_status_shizuku
    },
)

@Composable
internal fun sessionStatus(session: TerminalSessionInfo): String {
    val strings = uiStrings()
    val modeLabel = strings.terminalModeLabel(session.mode)
    return if (session.running) strings.get(R.string.console_running, modeLabel)
    else strings.get(R.string.console_finished, modeLabel, session.exitCode?.toString().orEmpty())
}

@Composable
internal fun TerminalSessionCard(row: TerminalSessionInfo, current: Boolean, enabled: Boolean, open: () -> Unit) {
    val strings = uiStrings()
    val status = sessionStatus(row)
    val title = row.label ?: row.sessionId
    val folder = java.io.File(row.workingDirectory).name
    val details = if (folder.isBlank()) status else strings.get(R.string.console_detail, status, folder)
    val summary = if (row.label == null) details else strings.get(R.string.console_detail, details, row.sessionId)
    SettingsCard {
        SettingsLink(if (current) strings.get(R.string.console_current, title) else title, summary,
            if (current) R.drawable.ic_chat_check else R.drawable.ic_chat_task, enabled, onClick = open)
    }
}

@Composable
internal fun TerminalDirectory(rows: List<TerminalSessionInfo>, selected: String?, dismiss: () -> Unit,
    choose: (String?) -> Unit) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(TerminalFilter.ALL) }
    val matches = remember(rows, query, filter) { rows.matchingSessions(query, filter) }
    val running = rows.count { it.running }
    val strings = uiStrings()
    ThetaBottomSheet(dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(strings.get(R.string.console_sessions), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                ThetaTextButton(onClick = { choose(null) }) { Text(strings.get(R.string.console_fresh)) }
            }
            ThetaSearchField(query, { query = it.take(256) }, strings.get(R.string.console_query))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TerminalFilter.entries.forEach { option ->
                    val count = when (option) {
                        TerminalFilter.ALL -> rows.size
                        TerminalFilter.RUNNING -> running
                        TerminalFilter.FINISHED -> rows.size - running
                    }
                    ThetaFilterChip(filter == option, { filter = option }, strings.get(option.label, count))
                }
            }
            key(query, filter) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (matches.isEmpty()) item { SettingsHintText(strings.get(R.string.console_none)) }
                    items(matches, key = { it.sessionId }) { row ->
                        TerminalSessionCard(row, row.sessionId == selected, true) { choose(row.sessionId) }
                    }
                }
            }
        }
    }
}
