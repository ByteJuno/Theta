package io.github.bytejuno.thetacore.mcp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.delay

private enum class CallFilter(val label: Int) {
    ALL(R.string.mcp_calls_all), HOST(R.string.mcp_calls_host), CLIENT(R.string.mcp_calls_client),
    ISSUES(R.string.mcp_calls_issues),
}

private val McpCallRow.issue get() = outcome == CallOutcome.ERROR || outcome == CallOutcome.UNKNOWN

@Composable
internal fun McpCallHistory(manager: McpManager, incoming: Boolean, close: () -> Unit) {
    val connections by manager.connections.collectAsState()
    val names = remember(connections) { connections.associate { it.id to it.name } }
    McpCallsScreen(manager.calls, names, incoming, close)
}

@Composable
internal fun McpCallsScreen(calls: McpCalls, names: Map<String, String>, incoming: Boolean, close: () -> Unit) {
    val strings = uiStrings()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(if (incoming) CallFilter.HOST else CallFilter.ALL) }
    var clearing by remember { mutableStateOf(false) }
    val rows by calls.rows.collectAsState()
    val active = LocalThetaPageActive.current
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(calls, active, owner) {
        if (active) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { calls.expire(); delay(30_000) }
        }
    }
    LaunchedEffect(rows.isEmpty()) {
        if (rows.isEmpty()) { clearing = false; query = "" }
    }
    val visible = remember(rows, names, query, filter) {
        val terms = query.trim().split(' ', '\n', '\t', '　').filter(String::isNotBlank)
        rows.filter { row ->
            val included = when (filter) {
                CallFilter.ALL -> true
                CallFilter.HOST -> row.connection == null
                CallFilter.CLIENT -> row.connection != null
                CallFilter.ISSUES -> row.issue
            }
            included && terms.all { term ->
                row.tool.orEmpty().contains(term, true) || names[row.connection].orEmpty().contains(term, true)
            }
        }
    }
    if (clearing) ThetaDialog(title = strings.get(R.string.mcp_calls_confirm),
        onDismissRequest = { clearing = false }, confirmLabel = strings.get(R.string.mcp_calls_clear),
        dismissLabel = strings.get(R.string.cancel), destructive = true,
        onConfirm = { calls.clear(); query = ""; clearing = false }) { Text(strings.get(R.string.mcp_calls_detail)) }
    ToolsPage(strings.get(R.string.mcp_calls_title), close, actions = {
        if (rows.isNotEmpty()) TextButton(onClick = { clearing = true }) { Text(strings.get(R.string.mcp_calls_clear)) }
    }) {
        LazyColumn(Modifier.weight(1f).imePadding(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsHintText(strings.get(R.string.mcp_calls_hint, McpCalls.LIMIT))
                    if (rows.isNotEmpty() || query.isNotEmpty()) {
                        ThetaTextField(query, { query = it.take(128) }, Modifier.fillMaxWidth(), singleLine = true,
                            leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                            placeholder = { Text(strings.get(R.string.mcp_calls_query)) })
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        CallFilter.entries.forEach { option ->
                            ThetaFilterChip(filter == option, { filter = option }, strings.get(option.label))
                        }
                    }
                }
            }
            if (visible.isEmpty()) item {
                SettingsCard {
                    Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                        Text(strings.get(if (rows.isEmpty()) R.string.mcp_calls_none else R.string.mcp_calls_miss),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else item { SettingsSectionTitle(strings.get(R.string.mcp_calls_counts, visible.size, visible.count { it.issue })) }
            items(visible, key = { it.sequence }) { row ->
                val status = when (row.outcome) {
                    CallOutcome.OK -> R.string.mcp_calls_ok
                    CallOutcome.RUNNING -> R.string.mcp_calls_running
                    CallOutcome.ERROR -> R.string.mcp_calls_failed
                    CallOutcome.UNKNOWN -> R.string.mcp_calls_unknown
                    CallOutcome.CANCELLED -> R.string.mcp_calls_cancelled
                }
                val origin = if (row.connection == null) strings.get(R.string.mcp_calls_host) else
                    strings.get(R.string.mcp_calls_outgoing, names[row.connection] ?: strings.get(R.string.mcp_calls_other))
                val time = remember(strings, row.started) { strings.dateTime(row.started) }
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(row.tool ?: strings.get(R.string.mcp_calls_unknown_tool), Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium)
                            Text(strings.get(status), style = MaterialTheme.typography.labelLarge,
                                color = when {
                                    row.issue -> MaterialTheme.colorScheme.error
                                    row.outcome == CallOutcome.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
                                    else -> MaterialTheme.colorScheme.primary
                                })
                        }
                        Text(origin, style = MaterialTheme.typography.bodyMedium)
                        Text(row.durationMs?.let { strings.get(R.string.mcp_calls_elapsed, time, it) } ?: time,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
