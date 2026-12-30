package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.plugin.ProviderTemplateProtocol
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.*
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.utils.overScrollVertical

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelEditSheet(original: EnabledModel, providerProtocol: String, providerName: String, endpoint: String,
    defaults: OpenAiChatConfig.Compat, enabled: Boolean, canProbe: Boolean,
    probe: suspend (EnabledModel) -> ModelProbeResult, close: () -> Unit, save: (EnabledModel) -> Unit, remove: () -> Unit,
    suggestedContextWindow: Int? = null,
    resolvedPrice: io.github.bytejuno.thetacore.usage.ResolvedModelPrice? = null,
    hasCustomPrice: Boolean = false,
    referencePrices: List<io.github.bytejuno.thetacore.usage.ReferencePriceCandidate> = emptyList(),
    onSavePrice: ((io.github.bytejuno.thetacore.usage.ModelPrice) -> Unit)? = null,
    onClearPrice: (() -> Unit)? = null,
    noAuth: Boolean = false, allowOverrides: Boolean = true, saved: EnabledModel? = null, reuseKey: Boolean = false) {
    val strings = uiStrings()
    val hyper = LocalThetaThemeTokens.current.hyper
    val scope = rememberCoroutineScope()
    var model by remember(original.modelId) { mutableStateOf(original) }
    var alias by remember { mutableStateOf(original.alias.orEmpty()) }
    var context by remember { mutableStateOf(original.contextWindow?.toString().orEmpty()) }
    var output by remember { mutableStateOf(original.parameters.maxOutputTokens?.toString().orEmpty()) }
    var generation by remember { mutableStateOf(ModelGenerationDraft.from(original)) }
    var expanded by remember { mutableStateOf(false) }
    var useRoute by remember(original.modelId) {
        mutableStateOf(original.protocolOverride != null || original.baseUrlOverride != null)
    }
    var url by remember(original.modelId) { mutableStateOf(original.baseUrlOverride.orEmpty()) }
    val overrideUrl = url.trim().takeIf { useRoute && it.isNotEmpty() && it != endpoint.trim() }
    val protocol = model.protocolOverride ?: providerProtocol
    // Keep the image selection in the draft if the user switches back before saving.
    val chatOnly = protocol == ProviderTemplateProtocol.ANTHROPIC.wire
    val effective = model.copy(baseUrlOverride = overrideUrl, chat = model.chat || chatOnly, image = model.image && !chatOnly)
    val routeValid = effective.routeAllowed(providerProtocol, endpoint.trim(), noAuth)
    val needsKey = reuseKey && effective.needsNewKey(endpoint.trim(), saved)
    var nativeValid by remember(protocol) { mutableStateOf(true) }
    var probing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ModelProbeResult?>(null) }
    var editingPrice by remember { mutableStateOf(false) }
    val aliasValid = alias.isBlank() || validProfileDisplayName(alias)
    val contextValid = validContextDraft(context)
    val outputValid = isNativeProtocol(protocol) || validOutputDraft(output)
    val candidate = if (aliasValid && contextValid && outputValid && nativeValid && routeValid) generation.resolved(effective, protocol, defaults.reasoningField)?.copy(
        alias = alias.takeIf { it.isNotBlank() }, contextWindow = context.toIntOrNull(),
    ) else null
    val editable = enabled && !probing
    LaunchedEffect(model, alias, context, output, generation, url, useRoute) { result = null }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f, fill = false).then(if (hyper) Modifier.overScrollVertical() else Modifier)
                .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LlmBrandBadge(resolveModelBrand(model.modelId, model.label, providerName, overrideUrl ?: endpoint, protocol), size = 32.dp)
                    Column(Modifier.weight(1f)) {
                        Text(strings.get(R.string.model_edit_title), style = MaterialTheme.typography.titleLarge)
                        Text(model.modelId, style = MaterialTheme.typography.bodySmall)
                    }
                    ThetaSheetNavigation(close)
                }
                ThetaTextField(alias, { alias = it }, enabled = editable, isError = !aliasValid, modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.get(R.string.providers_alias)) })
                if (allowOverrides || useRoute) {
                    fun selectProtocol(value: String?) {
                        val next = value ?: providerProtocol
                        model = model.copy(protocolOverride = value)
                        if (next != protocol) {
                            output = model.parameters.maxOutputTokens?.toString().orEmpty()
                            if (isNativeProtocol(next)) {
                                val levels = if (generation.levels == levelsDraft(model.reasoningLevels)) model.reasoningLevels
                                    else parseLevels(generation.levels)
                                model = model.forProtocolChange(next, levels)
                                generation = generation.copy(levels = levelsDraft(model.reasoningLevels))
                            }
                        }
                    }
                    ProviderCheck(strings.get(R.string.model_route_override), useRoute, editable) {
                        useRoute = it
                        if (!it) {
                            selectProtocol(null)
                            url = ""
                        }
                    }
                    if (useRoute) {
                        ProviderProtocolChoice(protocol, editable) { selectProtocol(it.takeUnless { p -> p == providerProtocol }) }
                        ThetaTextField(url, { url = it }, modifier = Modifier.fillMaxWidth(), enabled = editable,
                            singleLine = true, isError = !routeValid, label = { Text(strings.get(R.string.model_route_url)) },
                            placeholder = { Text(endpoint) },
                            supportingText = { Text(strings.get(if (routeValid) R.string.model_route_help else R.string.model_route_invalid)) })
                        if (needsKey) Text(strings.get(R.string.model_route_key), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (chatOnly && model.image) {
                    Text(strings.get(R.string.model_route_chat_only), style = MaterialTheme.typography.bodySmall)
                }
                if (!chatOnly) {
                    ProviderCheck(strings.get(R.string.providers_chat_use), model.chat, editable && (model.image || !model.chat)) { model = model.copy(chat = it) }
                    ProviderCheck(strings.get(R.string.providers_image_use), model.image, editable && (model.chat || !model.image)) { model = model.copy(image = it) }
                }
                val autoHint = remember(model.modelId, suggestedContextWindow) {
                    suggestedContextWindow ?: inferKnownContextWindow(model.modelId)
                }
                ThetaTextField(context, { context = it }, enabled = editable, isError = !contextValid, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text(strings.get(R.string.model_context_window)) },
                    supportingText = {
                        Text(
                            if (autoHint != null) strings.get(R.string.model_context_window_auto_hint, formatContextWindowShort(autoHint))
                            else strings.get(R.string.model_context_window_hint),
                        )
                    })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (autoHint != null) {
                        ThetaFilterChip(context.toIntOrNull() == autoHint, { context = autoHint.toString() },
                            strings.get(R.string.model_context_auto_chip, formatContextWindowShort(autoHint)), enabled = editable)
                    }
                    contextPresets.filter { it.second != autoHint }.forEach { (label, tokens) ->
                        ThetaFilterChip(context.toIntOrNull() == tokens, { context = tokens.toString() }, strings.get(label), enabled = editable)
                    }
                }
                when (protocol) {
                    ProviderTemplateProtocol.ANTHROPIC.wire -> AnthropicModelOptions(model, editable, { model = it }, { nativeValid = it })
                    ProviderTemplateProtocol.GEMINI.wire -> GeminiModelOptions(model, editable, { model = it }, { nativeValid = it })
                    else -> {
                        val catalogMax = model.catalogMaxOutputTokens
                        ThetaTextField(output, { value ->
                            output = value
                            if (validOutputDraft(value)) model = model.copy(parameters = anthropicParameters(model.parameters, maxTokens = value.toIntOrNull()))
                        }, enabled = editable, isError = !outputValid, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            label = { Text(strings.get(R.string.model_max_output_tokens)) },
                            supportingText = {
                                Text(
                                    if (catalogMax != null) strings.get(R.string.model_max_output_override_hint, catalogMax)
                                    else strings.get(R.string.model_max_output_override_blank_hint),
                                )
                            })
                    }
                }
                run {
                    val protocolOptions = remember(protocol) { protocolReasoningLevelOptions(protocol) }
                    val autoDetectedLevels = remember(protocol, model.modelId) {
                        io.github.bytejuno.thetacore.chat.defaultReasoningLevelsForProtocol(protocol, model.modelId, null)
                    }
                    val parsedDraftLevels = remember(generation.levels, model.reasoningLevels) {
                        if (generation.levels == levelsDraft(model.reasoningLevels)) model.reasoningLevels
                        else parseLevels(generation.levels)
                    }
                    val isExplicitlyDisabled = parsedDraftLevels != null && parsedDraftLevels.isEmpty()
                    val isManualOverride = parsedDraftLevels != null
                    val reasoningEnabled = !isExplicitlyDisabled && (
                        !parsedDraftLevels.isNullOrEmpty() || autoDetectedLevels.isNotEmpty() || model.parameters.reasoningLevel != null
                    )
                    val activeLevels = parsedDraftLevels ?: autoDetectedLevels
                    fun applyReasoningLevels(next: List<String>?) {
                        val normalized = next?.let {
                            if (it.isEmpty()) emptyList()
                            else io.github.bytejuno.thetacore.chat.canonicalSortReasoningLevels(it)
                        }
                        val nextDefault = when {
                            normalized != null && normalized.isEmpty() -> null
                            normalized != null && model.parameters.reasoningLevel != null &&
                                normalized.none { it.equals(model.parameters.reasoningLevel, ignoreCase = true) } -> null
                            else -> model.parameters.reasoningLevel
                        }
                        model = model.copy(
                            parameters = anthropicParameters(model.parameters, effort = nextDefault),
                            reasoningLevels = normalized,
                        )
                        generation = generation.copy(levels = levelsDraft(normalized))
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Box(Modifier.weight(1f)) {
                            ProviderCheck(
                                label = strings.get(R.string.model_reasoning_support_title),
                                checked = reasoningEnabled,
                                enabled = editable,
                            ) { checked ->
                                if (!checked) {
                                    applyReasoningLevels(emptyList())
                                } else {
                                    val seed = autoDetectedLevels.ifEmpty { DEFAULT_SEED_REASONING_LEVELS }
                                    applyReasoningLevels(seed)
                                }
                            }
                        }
                        if (isManualOverride) {
                            ThetaTextButton(
                                enabled = editable,
                                onClick = { applyReasoningLevels(null) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(strings.get(R.string.model_reasoning_restore_auto), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    if (reasoningEnabled) {
                        Text(strings.get(R.string.model_reasoning_levels_select_title), style = MaterialTheme.typography.titleSmall)
                        ReasoningEffortMultiSelectChips(
                            options = protocolOptions,
                            selected = activeLevels,
                            enabled = editable,
                            onToggleLevel = { level ->
                                val next = toggleReasoningLevelSelection(activeLevels, level)
                                applyReasoningLevels(next)
                            },
                        )
                        Text(
                            strings.get(R.string.model_reasoning_levels_select_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (protocol != ProviderTemplateProtocol.ANTHROPIC.wire && protocol != ProviderTemplateProtocol.GEMINI.wire) {
                            Text(strings.get(R.string.model_reasoning_default_title), style = MaterialTheme.typography.titleSmall)
                            val defaultChoices: List<String?> = buildList {
                                add(null)
                                activeLevels.forEach { if (it !in this) add(it) }
                                model.parameters.reasoningLevel?.let { if (it !in this) add(it) }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                defaultChoices.forEach { level ->
                                    val label = reasoningLevelLabelRes(level)?.let(strings::get) ?: level.orEmpty()
                                    ThetaFilterChip(
                                        selected = model.parameters.reasoningLevel == level,
                                        onClick = { model = model.withSelectedReasoningLevel(level) },
                                        label = label,
                                        enabled = editable,
                                    )
                                }
                            }
                        }
                    }
                }
                ProviderExpandRow(strings.get(R.string.model_generation_parameters), expanded, editable) { expanded = !expanded }
                ThetaExpandable(expanded, spacing = 8.dp) {
                    ModelGenerationFields(generation, protocol, model.compat?.reasoningField ?: defaults.reasoningField, editable) { generation = it }
                    if (hasCompatOptions(protocol)) {
                        ProviderCheck(strings.get(R.string.providers_override), model.compat != null, editable) { model = model.copy(compat = if (it) defaults else null) }
                        model.compat?.let { compat ->
                            if (protocol == ProviderTemplateProtocol.OPENAI_CHAT.wire) ProviderCompat(compat, editable) { model = model.copy(compat = it) }
                            else ResponsesCompat(compat, editable) { model = model.copy(compat = it) }
                        }
                    }
                }
                if (onSavePrice != null) {
                    SettingsCard {
                        SettingsLink(
                            title = strings.get(R.string.model_pricing_row_title),
                            summary = if (resolvedPrice == null) strings.get(R.string.model_pricing_row_unset)
                            else strings.get(
                                R.string.model_pricing_row_value,
                                io.github.bytejuno.thetacore.usage.formatPriceRateSummary(resolvedPrice.price),
                                strings.get(io.github.bytejuno.thetacore.usage.priceSourceLabelRes(resolvedPrice.source)),
                            ),
                            onClick = { editingPrice = true },
                        )
                    }
                }
                ThetaSecondaryButton(modifier = Modifier.fillMaxWidth(), enabled = editable && canProbe && !needsKey && candidate != null, onClick = {
                    val draft = candidate ?: return@ThetaSecondaryButton
                    probing = true; result = null
                    scope.launch {
                        try { result = withContext(Dispatchers.IO) { probe(draft) } }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { result = failedProbeResult() }
                        finally { probing = false }
                    }
                }) { Text(strings.get(if (probing) R.string.model_probe_testing else R.string.model_probe_test)) }
                result?.let { ProbeResultCard(it) }
                ThetaTextButton(enabled = editable, onClick = remove, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    contentColor = MaterialTheme.colorScheme.error) {
                    Text(strings.get(R.string.providers_remove_model))
                }
            }
            ThetaPrimaryButton(enabled = editable && candidate != null, onClick = { candidate?.let(save) },
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) { Text(strings.get(R.string.chat_save)) }
        }
    }
    if (editingPrice && onSavePrice != null) {
        io.github.bytejuno.thetacore.usage.ModelPriceEditSheet(
            modelId = model.modelId,
            resolved = resolvedPrice,
            hasCustomOverride = hasCustomPrice,
            referenceCatalog = referencePrices,
            onSave = onSavePrice,
            onReset = { onClearPrice?.invoke() },
            onDismiss = { editingPrice = false },
        )
    }
}

@Composable
private fun ModelGenerationFields(
    value: ModelGenerationDraft,
    protocol: String,
    reasoningField: String?,
    enabled: Boolean,
    change: (ModelGenerationDraft) -> Unit,
) {
    val strings = uiStrings()
    val temperatureMax = if (protocol == ProviderTemplateProtocol.ANTHROPIC.wire) 1.0 else 2.0
    ThetaTextField(value.temperature, { change(value.copy(temperature = it)) }, enabled = enabled,
        isError = !validDecimalDraft(value.temperature, temperatureMax), singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), label = { Text(strings.get(R.string.model_temperature)) })
    ThetaTextField(value.topP, { change(value.copy(topP = it)) }, enabled = enabled, isError = !validDecimalDraft(value.topP, 1.0),
        singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        label = { Text(strings.get(R.string.model_top_p)) })
    ProviderCheck(strings.get(R.string.model_parallel_tool_calls), value.parallel == true, enabled) { change(value.copy(parallel = it)) }
    if (protocol != ProviderTemplateProtocol.OPENAI_RESPONSES.wire) ThetaTextField(value.stops, { change(value.copy(stops = it)) },
        enabled = enabled, isError = !validStops(value.stops), minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth(),
        label = { Text(strings.get(R.string.model_stop_sequences)) }, supportingText = { Text(strings.get(R.string.model_stop_sequences_hint)) })
    ThetaTextField(value.levels, { change(value.copy(levels = it)) }, enabled = enabled, isError = !validLevels(value.levels),
        modifier = Modifier.fillMaxWidth(), label = { Text(strings.get(R.string.model_reasoning_levels)) },
        supportingText = { Text(strings.get(R.string.model_reasoning_levels_hint)) })
    ThetaTextField(value.system, { change(value.copy(system = it)) }, enabled = enabled, isError = value.system.length > MAX_SYSTEM_PROMPT_CHARS,
        minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth(), label = { Text(strings.get(R.string.chat_system_prompt)) })
    CustomBodyEditorCard(
        value = value.extra,
        protocol = protocol,
        reasoningField = reasoningField,
        hintRes = R.string.model_extra_body_merge_hint,
        enabled = enabled,
        onChange = { change(value.copy(extra = it)) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResponsesCompat(value: OpenAiChatConfig.Compat, enabled: Boolean, change: (OpenAiChatConfig.Compat) -> Unit) {
    val strings = uiStrings()
    ProviderCheck(strings.get(R.string.chat_compat_image_input), value.supportsImageInput, enabled) { change(value.withCapabilities(images = it)) }
    Text(strings.get(R.string.providers_schema))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SchemaProfile.entries.forEach { schema ->
            ThetaFilterChip(value.schemaProfile == schema, { change(value.withCapabilities(schema = schema)) }, strings.get(schema.label), enabled = enabled)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProbeResultCard(result: ModelProbeResult) {
    val strings = uiStrings()
    SettingsCard {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(R.string.model_probe_text to result.text, R.string.model_probe_tools to result.tools, R.string.model_probe_vision to result.vision).forEach { (label, status) ->
                    SettingsStatusBadge(strings.get(R.string.model_probe_badge, strings.get(label), strings.get(status.label)), status == ProbeStatus.PASS)
                }
            }
            Text(strings.get(R.string.model_probe_latency, result.latencyMs), style = MaterialTheme.typography.bodySmall)
            result.errorMessage?.let { Text(strings.get(probeErrorLabel(it)), color = MaterialTheme.colorScheme.error) }
        }
    }
}
