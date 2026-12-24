package io.github.bytejuno.thetacore.automation

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings

internal fun TaskToolScope.historyLabel(strings: UiStrings): String {
    if (groups == null || groups.size < 2) return summary(strings)
    return TaskToolGroup.entries.filter { it in groups }.map { strings.get(it.title) }
        .reduce { label, next -> strings.get(R.string.task_center_run_info, label, next) }
}

internal fun TaskToolScope.summary(strings: UiStrings) = when {
    groups == null -> strings.get(R.string.task_tools_inherit)
    groups.isEmpty() -> strings.get(R.string.task_tools_none)
    this == TaskToolScope.WEB_ONLY -> strings.get(R.string.task_tools_only)
    groups.size == 1 -> strings.get(groups.single().title)
    else -> strings.get(R.string.task_tools_count, groups.size)
}

@Composable
internal fun TaskToolSheet(initial: TaskToolScope, dismiss: () -> Unit, apply: (TaskToolScope) -> Unit) {
    val strings = uiStrings()
    var mode by rememberSaveable { mutableIntStateOf(when (initial) {
        TaskToolScope() -> R.string.task_tools_inherit
        TaskToolScope.NO_TOOLS -> R.string.task_tools_none
        TaskToolScope.WEB_ONLY -> R.string.task_tools_only
        else -> R.string.task_tools_custom
    }) }
    var names by rememberSaveable { mutableStateOf(initial.encoded().orEmpty()) }
    val selection = remember(mode, names) { when (mode) {
        R.string.task_tools_inherit -> TaskToolScope()
        R.string.task_tools_none -> TaskToolScope.NO_TOOLS
        R.string.task_tools_only -> TaskToolScope.WEB_ONLY
        else -> TaskToolScope.decode(names)
    } }
    val custom = mode == R.string.task_tools_custom
    val selected = selection.groups.orEmpty()
    val scroll = rememberScrollState()
    ThetaBottomSheet(onDismissRequest = dismiss, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()
            .padding(horizontal = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(strings.get(R.string.task_tools_title), style = MaterialTheme.typography.titleLarge)
                    if (custom) Text(strings.get(R.string.task_tools_count, selected.size), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall)
                }
                ThetaTextButton(onClick = dismiss) { Text(strings.get(R.string.cancel)) }
                ThetaTextButton(onClick = { apply(selection) }) {
                    Text(strings.get(R.string.task_tools_confirm))
                }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(R.string.task_tools_inherit, R.string.task_tools_only, R.string.task_tools_none,
                        R.string.task_tools_custom).forEach { item ->
                        ThetaFilterChip(mode == item, {
                            if (item == R.string.task_tools_custom && !custom && names.isEmpty()) names = selection.encoded().orEmpty()
                            mode = item
                        }, strings.get(item))
                    }
                }
                SettingsHintText(strings.get(if (selection.groups == null) R.string.task_tools_legacy else R.string.task_tools_hint))
                if (custom) {
                    ToolSection(R.string.task_tools_group_data, listOf(TaskToolGroup.CLOCK, TaskToolGroup.WEB,
                        TaskToolGroup.BROWSER, TaskToolGroup.FILE_READ, TaskToolGroup.FILE_WRITE,
                        TaskToolGroup.MEMORY_READ, TaskToolGroup.MEMORY_WRITE), selected) { names = it }
                    ToolSection(R.string.task_tools_group_more, listOf(TaskToolGroup.IMAGE, TaskToolGroup.SKILLS,
                        TaskToolGroup.DELEGATE, TaskToolGroup.MCP), selected) { names = it }
                    ToolSection(R.string.task_tools_group_device, listOf(TaskToolGroup.DEVICE_READ,
                        TaskToolGroup.DEVICE_ACTION, TaskToolGroup.SCREEN_READ, TaskToolGroup.SCREEN_INPUT,
                        TaskToolGroup.TERMINAL, TaskToolGroup.ROOT), selected) { names = it }
                }
            }
        }
    }
}

@Composable
private fun ToolSection(title: Int, items: List<TaskToolGroup>, selected: Set<TaskToolGroup>, update: (List<String>) -> Unit) {
    val strings = uiStrings()
    SettingsSectionTitle(strings.get(title))
    SettingsCard {
        items.forEachIndexed { index, group ->
            if (index > 0) SettingsCardDivider()
            SettingsSwitchRow(strings.get(group.title), group in selected, { on ->
                update((if (on) selected + group else selected - group).map { it.name })
            }, subtitle = strings.get(group.detail))
        }
    }
}
