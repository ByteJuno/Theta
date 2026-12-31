package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.subagent.reasoningResource
import io.github.bytejuno.thetacore.subagent.subagentCatalog
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

@Composable
internal fun WithChatCatalog(host: ThetaApplication, session: String? = null, content: @Composable (ProviderCatalog?, Boolean, () -> Unit) -> Unit) {
    val revision by host.providerSettings.revision.collectAsState()
    val providers by host.plugins.modelProviders.providers.collectAsState()
    val selected by host.plugins.modelProviders.selectedPluginModel.collectAsState()
    var retry by remember { mutableIntStateOf(0) }
    var models by remember { mutableStateOf<ProviderCatalog?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(revision, providers, selected, retry, session) {
        failed = false
        models = null
        try { models = withContext(Dispatchers.IO) { host.subagentCatalog(session) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    content(models, failed) { retry++ }
}

@Composable
internal fun TaskModelCard(title: String, models: ProviderCatalog?, failed: Boolean, busy: Boolean,
    pinned: ModelRef?, reasoning: String?, manage: () -> Unit, retry: () -> Unit, automatic: String? = null,
    automaticLabel: Int = R.string.titles_automatic,
    onModel: (ModelRef?, ProviderCatalog) -> Unit, onReasoning: (String?) -> Unit) {
    val strings = uiStrings()
    var picker by rememberSaveable { mutableStateOf(false) }
    val enabled = !busy
    val choices = remember(models) { models?.choices(ModelPurpose.CHAT, String()).orEmpty() }
    val current = choices.firstOrNull { it.ref == (pinned ?: models?.bindings?.activeChatModelRef) }
    val levels = remember(models, pinned) { models?.reasoningChoices(pinned).orEmpty() }
    val modelSummary = when {
        current == null && pinned != null -> strings.get(R.string.subagents_missing, pinned.modelId)
        current == null -> strings.get(R.string.subagents_empty)
        pinned == null -> strings.get(R.string.subagents_following, current.label)
        else -> strings.get(R.string.subagents_selected, current.provider, current.label)
    }
    SettingsSectionTitle(strings.get(R.string.subagents_models))
    when {
        failed -> SettingsEmptyStateCard(R.drawable.ic_settings_models, strings.get(R.string.subagents_load_failed),
            strings.get(R.string.subagents_follow), strings.get(R.string.subagents_retry), onAction = retry)
        models == null -> ThetaLinearProgress(Modifier.fillMaxWidth())
        else -> SettingsCard {
            SettingsLink(title, modelSummary, enabled = enabled) { picker = true }
            if (current == null) {
                SettingsCardDivider()
                SettingsLink(strings.get(R.string.chat_profile_manage), null, enabled = enabled, onClick = manage)
            }
            if (levels.isNotEmpty()) {
                SettingsCardDivider()
                val options = listOfNotNull(automatic) + listOf(null) + levels
                SettingsOptions(strings.get(R.string.subagents_reasoning), options,
                    if (reasoning in options) reasoning else automatic, enabled, { level ->
                        if (level != null && level == automatic) strings.get(automaticLabel)
                        else reasoningResource(level)?.let { strings.get(it) } ?: level.orEmpty()
                    }, onReasoning)
            }
        }
    }
    if (picker && models != null) {
        ProviderModelSheet(catalog = models.copy(bindings = models.bindings.copy(activeChatModelRef = pinned)),
            purpose = ModelPurpose.CHAT, enabled = enabled, busy = busy, error = null, close = { picker = false },
            select = { picker = false; onModel(it, models) }, manage = { picker = false; manage() },
            groupByProvider = true, header = {
                Text(title, style = MaterialTheme.typography.titleLarge)
                SettingsRadioRow(strings.get(R.string.subagents_follow), pinned == null, enabled,
                    subtitle = models.availableChatModel()?.label) {
                    picker = false
                    onModel(null, models)
                }
            })
    }
}

@Composable
internal fun <T> SettingsOptions(title: String, choices: List<T>, selected: T, enabled: Boolean,
    label: @Composable (T) -> String, select: (T) -> Unit) {
    if (choices.isEmpty()) return
    val index = choices.indexOf(selected).coerceAtLeast(0)
    val labels = choices.map { label(it) }
    // At large text sizes the two-column picker can split words in both columns.
    // Reuse the stacked title and summary row with the same selectable menu.
    if (LocalThetaThemeTokens.current.hyper && LocalDensity.current.fontScale < 1.3f) {
        val colors = MaterialTheme.colorScheme
        val isDark = colors.surface.luminance() < 0.5f
        val popupColors = thetaPopupSurfaceColors(colors, isDark)
        top.yukonga.miuix.kmp.preference.WindowDropdownPreference(
            title = title,
            items = labels,
            selectedIndex = index,
            enabled = enabled,
            dropdownColors = top.yukonga.miuix.kmp.basic.DropdownDefaults.dropdownColors(
                contentColor = colors.onSurface,
                summaryColor = colors.onSurfaceVariant,
                containerColor = popupColors.container,
                selectedContentColor = colors.primary,
                selectedSummaryColor = colors.primary,
                selectedContainerColor = colors.primaryContainer.copy(alpha = if (isDark) 0.28f else 0.45f),
                selectedIndicatorColor = colors.primary,
            ),
            onSelectedIndexChange = { next ->
                if (enabled && next in choices.indices && next != index) select(choices[next])
            },
        )
    } else {
        var expanded by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxWidth()) {
            SettingsLink(title, labels[index], enabled = enabled) { expanded = true }
            ThetaDropdownMenu(expanded && enabled, { expanded = false }) {
                labels.forEachIndexed { i, text ->
                    ThetaMenuItem(text = { Text(text) },
                        modifier = Modifier.semantics { this.selected = i == index },
                        leadingIcon = {
                            if (i == index) Icon(painterResource(R.drawable.ic_chat_check), null)
                        }, onClick = {
                            expanded = false
                            if (enabled && i != index) select(choices[i])
                        },
                    )
                }
            }
        }
    }
}
