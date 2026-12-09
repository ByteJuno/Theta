package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsItemGroup
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.plugin.ProviderTemplateProtocol
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.ProviderTemplate
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import kotlinx.coroutines.*
import java.util.UUID
import io.github.bytejuno.thetacore.settings.SettingsPage

private enum class ProviderPage { DIRECTORY, ADD, EDIT }
private enum class EditorTab(val title: Int) {
    CONNECTION(R.string.providers_connection), MODELS(R.string.providers_models), ADVANCED(R.string.providers_advanced)
}

/** Non-saveable editor: typed secrets are discarded when the page is disposed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProviderConnectionsScreen(host: ThetaApplication, onClose: () -> Unit) {
    val strings = uiStrings()
    val store = host.providerSettings
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf(ProviderCatalog()) }
    var templates by remember { mutableStateOf<List<ProviderTemplate>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(ProviderPage.DIRECTORY) }
    var tab by remember { mutableStateOf(EditorTab.CONNECTION) }
    var picker by remember { mutableStateOf<ModelPurpose?>(null) }
    var editor by remember { mutableStateOf<ConfiguredProvider?>(null) }
    var form by remember { mutableStateOf(ProviderSettingsForm()) }
    var models by remember { mutableStateOf<List<EnabledModel>>(emptyList()) }
    var protocol by remember { mutableStateOf(ProviderTemplateProtocol.OPENAI_CHAT.wire) }
    var secret by remember { mutableStateOf("") }
    var selectedModel by remember { mutableStateOf<String?>(null) }
    var fetched by remember { mutableStateOf<List<String>>(emptyList()) }
    var custom by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf("") }
    var templateSource by remember { mutableStateOf<ProviderTemplate?>(null) }

    suspend fun reload() {
        loading = true
        try {
            catalog = withContext(Dispatchers.IO) { store.readProviderCatalog() }
            unreadable = false; replacing = false; error = null
            templates = host.plugins.activeProviderTemplates()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: ProviderSettingsException) { unreadable = true; error = providerFailureText(failure.failure) }
        catch (_: Exception) { error = R.string.chat_provider_read_failed }
        finally { loading = false }
    }
    LaunchedEffect(store) { reload() }
    fun operate(action: suspend () -> Unit) {
        busy = true; error = null; saved = false
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: ProviderSettingsException) { error = providerFailureText(failure.failure) }
            catch (_: IllegalArgumentException) { error = R.string.chat_provider_invalid }
            catch (_: Exception) { error = R.string.chat_provider_failed }
            finally { busy = false }
        }
    }
    fun edit(provider: ConfiguredProvider?) {
        page = ProviderPage.EDIT
        tab = EditorTab.CONNECTION
        error = null
        saved = false
        editor = provider; custom = ""; secret = ""; fetched = emptyList(); filter = ""; selectedModel = null; templateSource = null
        protocol = provider?.connection?.protocol ?: ProviderTemplateProtocol.OPENAI_CHAT.wire
        models = provider?.models.orEmpty()
        form = provider?.let { p ->
            val c = p.connection
            val m = p.models.first()
            ProviderSettingsForm.loaded(OpenAiProviderSettings(c.providerId, c.baseUrl, m.modelId, compat = c.compat))
                .copy(profileId = c.providerId, profileName = c.displayName, noAuth = c.noAuth, savedNoAuth = c.noAuth)
        } ?: ProviderSettingsForm()
    }
    fun home() {
        secret = ""
        page = ProviderPage.DIRECTORY
        replacing = false
        saved = false
        error = null
    }
    val editable = !loading && !busy && (!unreadable || replacing)
    key(page, tab) { SettingsPage(
        onBack = { if (page == ProviderPage.DIRECTORY) onClose() else home() }, canGoBack = !busy,
        title = when (page) {
            ProviderPage.DIRECTORY -> strings.get(R.string.providers_title)
            ProviderPage.ADD -> strings.get(R.string.providers_add)
            ProviderPage.EDIT -> editor?.connection?.displayName ?: strings.get(R.string.providers_add)
        },
        headerAction = {
            if (page == ProviderPage.DIRECTORY && !unreadable) TextButton(enabled = editable, onClick = { page = ProviderPage.ADD; saved = false }) {
                Text(strings.get(R.string.providers_add))
            }
            if (page == ProviderPage.EDIT) {
                if (models.isEmpty() && tab != EditorTab.MODELS) {
                    TextButton(enabled = editable, onClick = { tab = EditorTab.MODELS }) {
                        Text(strings.get(R.string.chat_profile_unconfigured))
                    }
                } else {
                    val canSave = editable && models.isNotEmpty() && form.endpoint.isNotBlank() &&
                        form.profileName.isNotBlank() && (form.noAuth || secret.isNotEmpty() || form.canReuseKey)
                    TextButton(enabled = canSave, onClick = {
                        operate {
                            val connection = ProviderConnection(form.profileId ?: UUID.randomUUID().toString(),
                                form.profileName.trim(), form.endpoint.trim(), protocol = protocol,
                                noAuth = form.noAuth, compat = form.providerCompat())
                            catalog = withContext(Dispatchers.IO) {
                                store.saveProvider(connection, models, if (connection.noAuth) "" else secret, replacing)
                            }
                            unreadable = false
                            home()
                            saved = true
                        }
                    }) { Text(strings.get(R.string.chat_save)) }
                }
            }
        },
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (loading || busy) ThetaLinearProgress(Modifier.fillMaxWidth())
                error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
                if (saved) Text(strings.get(R.string.settings_provider_saved))
                if (unreadable || error == R.string.providers_recovered) {
                    TextButton(enabled = !busy, onClick = { scope.launch { reload() } }) { Text(strings.get(R.string.chat_provider_reload)) }
                    if (unreadable) TextButton(enabled = !busy, onClick = { consent = true }) { Text(strings.get(R.string.chat_provider_reenter)) }
                }
                if (replacing) Text(strings.get(R.string.providers_replace_warning), color = MaterialTheme.colorScheme.error)
                when (page) {
                    ProviderPage.DIRECTORY -> if (!unreadable && !loading) {
                        SettingsSectionTitle(strings.get(R.string.settings_default_models))
                        SettingsItemGroup(ModelPurpose.entries.size) { index ->
                            val purpose = ModelPurpose.entries[index]
                            val ref = purpose.active(catalog)
                            val provider = catalog.providers.firstOrNull { it.connection.providerId == ref?.providerId }
                            SettingsLink(strings.get(purpose.title),
                                provider?.let { strings.get(R.string.providers_model_source, catalog.model(ref)?.label.orEmpty(), it.connection.displayName) }
                                    ?: strings.get(if (purpose == ModelPurpose.IMAGE) R.string.providers_image_none else R.string.chat_profile_unconfigured),
                                icon = if (catalog.model(ref) == null) R.drawable.ic_chat_model else null,
                                leadingContent = if (catalog.model(ref) != null) {
                                    { LlmBrandBadge(resolveModelBrand(catalog, ref), size = 34.dp) }
                                } else null,
                                enabled = editable && catalog.providers.isNotEmpty()) { picker = purpose }
                        }
                        SettingsSectionTitle(strings.get(R.string.providers_saved))
                        if (catalog.providers.isEmpty()) SettingsEmptyStateCard(
                            icon = R.drawable.ic_chat_model,
                            title = strings.get(R.string.providers_saved),
                            message = strings.get(R.string.providers_empty),
                            actionLabel = strings.get(R.string.providers_add),
                            actionEnabled = editable,
                            onAction = { page = ProviderPage.ADD; saved = false },
                        )
                        SettingsItemGroup(catalog.providers.size) { index ->
                            val p = catalog.providers[index]
                            SettingsLink(p.connection.displayName,
                                strings.get(R.string.providers_count, android.net.Uri.parse(p.connection.baseUrl).host.orEmpty(), p.models.size),
                                leadingContent = { LlmBrandBadge(resolveProviderBrand(p.connection), size = 36.dp) },
                                enabled = editable) { edit(p) }
                        }
                    }
                    ProviderPage.ADD -> {
                        ThetaSecondaryButton(enabled = editable, onClick = { edit(null) }) { Text(strings.get(R.string.providers_custom)) }
                        templates.forEach { t ->
                            SettingsCard {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        LlmBrandBadge(resolveProviderBrand(t.protocol.wire, t.host, t.name), size = 30.dp)
                                        Text(t.name, style = MaterialTheme.typography.titleSmall)
                                    }
                                    Text(strings.get(R.string.chat_provider_template_source, t.pluginName))
                                    Text(strings.get(R.string.chat_provider_template_host, t.host))
                                    if (t.authorUnverified) Text(strings.get(R.string.chat_provider_template_unverified), color = MaterialTheme.colorScheme.error)
                                    if (!t.supported) Text(strings.get(R.string.chat_provider_template_unsupported, t.protocol.wire))
                                    else TextButton(enabled = editable, onClick = {
                                        edit(null)
                                        protocol = t.protocol.wire
                                        // Copy through the same validated, key-free template projection used by #135.
                                        form = ProviderSettingsForm(endpoint = t.baseUrl, profileName = t.name)
                                        val c = t.compat ?: OpenAiChatConfig.Compat()
                                        form = form.copy(explicitCacheControl = c.explicitCacheControl, maxTokensField = c.maxTokensField,
                                            streamUsage = c.streamUsage, reasoningField = c.reasoningField.orEmpty(), replayReasoning = c.replayReasoning,
                                            supportsImageInput = c.supportsImageInput, schemaProfile = c.schemaProfile)
                                        fetched = t.models.map { it.id }; templateSource = t
                                    }) { Text(strings.get(R.string.chat_provider_template_use)) }
                                }
                            }
                        }
                    }
                    ProviderPage.EDIT -> {
                        val tabs = EditorTab.entries.filter { it != EditorTab.ADVANCED || protocol == ProviderTemplateProtocol.OPENAI_CHAT.wire }
                        ThetaSegmentedTabs(
                            labels = tabs.map { strings.get(it.title) },
                            selectedIndex = tabs.indexOf(tab).coerceAtLeast(0),
                            onSelect = { tab = tabs[it] },
                            enabled = !busy,
                            contentPadding = PaddingValues(vertical = 4.dp),
                        )
                        when (tab) {
                            EditorTab.CONNECTION -> {
                                ThetaTextField(form.profileName, { form = form.withProfileName(it) }, enabled = editable,
                                    label = { Text(strings.get(R.string.providers_name)) }, modifier = Modifier.fillMaxWidth())
                                ProviderProtocolChoice(protocol, editable) {
                                    protocol = it; fetched = emptyList()
                                    if (it in setOf(ProviderTemplateProtocol.ANTHROPIC.wire, ProviderTemplateProtocol.GEMINI.wire)) {
                                        form = form.copy(noAuth = false)
                                        models = models.map { model -> model.copy(chat = true, image = false) }
                                    }
                                }
                                val invalidEndpoint = form.endpoint.isNotBlank() && form.targetHost == null
                                ThetaTextField(form.endpoint, { form = form.copy(endpoint = it); fetched = emptyList() }, enabled = editable,
                                    isError = invalidEndpoint,
                                    label = { Text(strings.get(R.string.chat_endpoint)) },
                                    supportingText = when {
                                        invalidEndpoint -> ({ Text(strings.get(R.string.providers_url_invalid_inline), color = MaterialTheme.colorScheme.error) })
                                        form.targetHost != null -> ({ Text(strings.get(R.string.chat_provider_target_host, requireNotNull(form.targetHost)), color = MaterialTheme.colorScheme.primary) })
                                        else -> null
                                    },
                                    modifier = Modifier.fillMaxWidth())
                                templateSource?.let {
                                    Text(strings.get(R.string.chat_provider_template_copy_notice, it.pluginName))
                                    if (it.authorUnverified) Text(strings.get(R.string.chat_provider_template_unverified), color = MaterialTheme.colorScheme.error)
                                }
                                if (protocol !in setOf(ProviderTemplateProtocol.ANTHROPIC.wire, ProviderTemplateProtocol.GEMINI.wire))
                                    ProviderCheck(strings.get(R.string.chat_provider_no_auth), form.noAuth, editable) { form = form.copy(noAuth = it); secret = "" }
                                if (!form.noAuth) ThetaTextField(secret, { secret = it }, enabled = editable,
                                    visualTransformation = PasswordVisualTransformation(), label = { Text(strings.get(R.string.chat_key)) },
                                    supportingText = {
                                        Text(strings.get(when {
                                            form.canReuseKey -> R.string.providers_key_reuse
                                            form.saved == null -> R.string.providers_key_initial_hint
                                            else -> R.string.chat_provider_new_key
                                        }))
                                    },
                                    modifier = Modifier.fillMaxWidth())
                                if (editor != null) TextButton(enabled = editable,
                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), onClick = { operate {
                                    catalog = withContext(Dispatchers.IO) { store.deleteProvider(requireNotNull(editor).connection.providerId) }
                                    home()
                                } }) { Text(strings.get(R.string.providers_delete)) }
                            }
                            EditorTab.ADVANCED -> {
                                if (protocol == ProviderTemplateProtocol.OPENAI_CHAT.wire) {
                                    Text(strings.get(R.string.providers_defaults), style = MaterialTheme.typography.titleSmall)
                                    ProviderCompat(form.providerCompat(), editable) { c ->
                                        form = form.copy(maxTokensField = c.maxTokensField, reasoningField = c.reasoningField.orEmpty(), replayReasoning = c.replayReasoning,
                                            streamUsage = c.streamUsage, explicitCacheControl = c.explicitCacheControl, supportsImageInput = c.supportsImageInput, schemaProfile = c.schemaProfile)
                                    }
                                }
                            }
                            EditorTab.MODELS -> {
                                SettingsSectionTitle(strings.get(R.string.providers_fetch_section_title))
                                ThetaSecondaryButton(enabled = editable && form.targetHost != null && (form.noAuth || secret.isNotEmpty() || form.canReuseKey), onClick = {
                                    operate { fetched = store.fetchModels(form.endpoint, secret, form.profileId, form.noAuth, protocol) }
                                }) { Text(strings.get(R.string.chat_models_fetch)) }
                                if (fetched.isNotEmpty()) {
                                    ThetaTextField(filter, { filter = it }, label = { Text(strings.get(R.string.chat_models_filter)) }, modifier = Modifier.fillMaxWidth())
                                    fetched.filter { it.contains(filter, true) }.forEach { id ->
                                        ProviderCheck(id, models.any { it.modelId == id }, editable) { checked ->
                                            models = if (checked) models + anthropicTemplateModel(templateSource, id) else models.filterNot { it.modelId == id }
                                        }
                                    }
                                }
                                SettingsSectionTitle(strings.get(R.string.providers_manual_add_title))
                                ThetaTextField(custom, { custom = it }, enabled = editable, label = { Text(strings.get(R.string.providers_model_id_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                ThetaTonalButton(enabled = editable && custom.isNotBlank() && custom.length <= 256, onClick = {
                                    if (models.none { it.modelId == custom.trim() }) models = models + EnabledModel(custom.trim())
                                    selectedModel = custom.trim(); custom = ""
                                }) { Text(strings.get(R.string.providers_add_model)) }
                                models.forEach { model ->
                                    val isDefaultChat = editor != null && catalog.bindings.activeChatModelRef == ModelRef(editor!!.connection.providerId, model.modelId)
                                    val isDefaultImage = editor != null && catalog.bindings.activeImageModelRef == ModelRef(editor!!.connection.providerId, model.modelId)
                                    SettingsCard {
                                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            ProviderExpandRow(model.label, selectedModel == model.modelId, editable,
                                                brand = resolveModelBrand(model.modelId, model.label, form.profileName, form.endpoint, protocol, form.noAuth)) {
                                                selectedModel = if (selectedModel == model.modelId) null else model.modelId
                                            }
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                if (model.chat) io.github.bytejuno.thetacore.settings.SettingsStatusBadge(strings.get(R.string.providers_badge_chat), positive = true)
                                                if (model.image) io.github.bytejuno.thetacore.settings.SettingsStatusBadge(strings.get(R.string.providers_badge_image), positive = true)
                                                if (isDefaultChat) io.github.bytejuno.thetacore.settings.SettingsStatusBadge(strings.get(R.string.providers_badge_default_chat), positive = true)
                                                if (isDefaultImage) io.github.bytejuno.thetacore.settings.SettingsStatusBadge(strings.get(R.string.providers_badge_default_image), positive = true)
                                            }
                                            fun change(next: EnabledModel) { models = models.map { if (it.modelId == model.modelId) next else it } }
                                            if (protocol !in setOf(ProviderTemplateProtocol.ANTHROPIC.wire, ProviderTemplateProtocol.GEMINI.wire)) {
                                                ProviderCheck(strings.get(R.string.providers_chat_use), model.chat, editable && (model.image || !model.chat)) { change(model.copy(chat = it)) }
                                                ProviderCheck(strings.get(R.string.providers_image_use), model.image, editable && (model.chat || !model.image)) { change(model.copy(image = it)) }
                                            }
                                            if (selectedModel == model.modelId) {
                                                if (protocol == ProviderTemplateProtocol.ANTHROPIC.wire) AnthropicModelOptions(model, editable, ::change)
                                                if (protocol == ProviderTemplateProtocol.GEMINI.wire) GeminiModelOptions(model, editable, ::change)
                                                ThetaTextField(model.alias.orEmpty(), { if (it.isBlank() || validProfileDisplayName(it)) change(model.copy(alias = it.takeIf(String::isNotBlank))) },
                                                    enabled = editable, label = { Text(strings.get(R.string.providers_alias)) }, modifier = Modifier.fillMaxWidth())
                                                ThetaTextField(model.systemPrompt.orEmpty(), { if (it.length <= MAX_SYSTEM_PROMPT_CHARS) change(model.copy(systemPrompt = it)) },
                                                    enabled = editable, minLines = 2, maxLines = 6, label = { Text(strings.get(R.string.chat_system_prompt)) }, modifier = Modifier.fillMaxWidth())
                                                if (protocol == ProviderTemplateProtocol.OPENAI_CHAT.wire) {
                                                    ProviderCheck(strings.get(R.string.providers_override), model.compat != null, editable) { change(model.copy(compat = if (it) form.providerCompat() else null)) }
                                                    model.compat?.let { ProviderCompat(it, editable) { c -> change(model.copy(compat = c)) } }
                                                }
                                                TextButton(enabled = editable,
                                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                                    onClick = { models = models.filterNot { it.modelId == model.modelId } }) { Text(strings.get(R.string.providers_remove_model)) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
    ) }
    picker?.let { purpose ->
        ProviderModelSheet(catalog, purpose, enabled = editable, error = error, busy = busy, close = { picker = null }, select = { ref ->
            operate {
                catalog = withContext(Dispatchers.IO) {
                    if (purpose == ModelPurpose.CHAT) store.selectChatModel(requireNotNull(ref)) else store.selectImageModel(ref)
                }
                picker = null
            }
        })
    }
    if (consent) ThetaConfirmDialog(
        title = strings.get(R.string.chat_provider_reenter),
        message = strings.get(R.string.providers_replace_warning),
        confirmLabel = strings.get(R.string.providers_replace_confirm),
        dismissLabel = strings.get(R.string.chat_close),
        destructive = true,
        onConfirm = { consent = false; replacing = true; edit(null); error = null },
        onDismiss = { consent = false },
    )
}

@Composable
private fun ProviderExpandRow(label: String, expanded: Boolean, enabled: Boolean, brand: LlmBrand? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hyper = LocalThetaThemeTokens.current.hyper
    val strings = uiStrings()
    val description = strings.get(if (expanded) R.string.system_settings_expanded else R.string.system_settings_collapsed)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).hyperPressScale(enabled, source)
            .semantics { stateDescription = description }
            .clickable(enabled = enabled, role = Role.Button, interactionSource = source,
                indication = if (hyper) null else LocalIndication.current, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        brand?.let { LlmBrandBadge(it, size = 28.dp) }
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f))
        ThetaExpandChevron(expanded)
    }
}

@Composable
private fun ProviderCheck(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = change)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ThetaCheckbox(checked, null, enabled = enabled)
        Text(label, Modifier.weight(1f))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderCompat(value: OpenAiChatConfig.Compat, enabled: Boolean, change: (OpenAiChatConfig.Compat) -> Unit) {
    val strings = uiStrings()
    fun next(maxTokensField: String = value.maxTokensField, reasoningField: String? = value.reasoningField,
        replayReasoning: Boolean = value.replayReasoning, streamUsage: Boolean = value.streamUsage,
        cache: Boolean = value.explicitCacheControl, images: Boolean = value.supportsImageInput,
        schema: SchemaProfile = value.schemaProfile) = OpenAiChatConfig.Compat(maxTokensField = maxTokensField,
        reasoningField = reasoningField, replayReasoning = replayReasoning, streamUsage = streamUsage,
        explicitCacheControl = cache, supportsImageInput = images, schemaProfile = schema)
    var expanded by remember { mutableStateOf(false) }
    ProviderExpandRow(strings.get(if (expanded) R.string.chat_compat_hide else R.string.chat_compat_show), expanded, enabled) {
        expanded = !expanded
    }
    ThetaExpandable(expanded, spacing = 8.dp) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutputTokenField.entries.forEach { field ->
                ThetaFilterChip(value.maxTokensField == field.wire, { change(next(maxTokensField = field.wire)) },
                    strings.get(field.label), enabled = enabled)
            }
        }
        ProviderCheck(strings.get(R.string.chat_compat_cache), value.explicitCacheControl, enabled) { change(next(cache = it)) }
        ProviderCheck(strings.get(R.string.chat_compat_usage), value.streamUsage, enabled) { change(next(streamUsage = it)) }
        ProviderCheck(strings.get(R.string.chat_compat_image_input), value.supportsImageInput, enabled) { change(next(images = it)) }
        ThetaTextField(value.reasoningField.orEmpty(), { if (it.isEmpty() || validReasoningField(it)) change(next(reasoningField = it.ifEmpty { null }, replayReasoning = value.replayReasoning && it.isNotEmpty())) },
            enabled = enabled, label = { Text(strings.get(R.string.chat_compat_reasoning)) }, modifier = Modifier.fillMaxWidth())
        ProviderCheck(strings.get(R.string.chat_compat_replay), value.replayReasoning, enabled && value.reasoningField != null) { change(next(replayReasoning = it)) }
        Text(strings.get(R.string.providers_schema))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SchemaProfile.entries.forEach { schema ->
                ThetaFilterChip(value.schemaProfile == schema, { change(next(schema = schema)) },
                    strings.get(schema.label), enabled = enabled)
            }
        }
    }
}

internal val SchemaProfile.label: Int get() = when (this) {
    SchemaProfile.FULL -> R.string.providers_schema_full
    SchemaProfile.NO_TOP_LEVEL_COMBINATORS -> R.string.providers_schema_no_combinators
    SchemaProfile.BASIC -> R.string.providers_schema_basic
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProviderBindingChoices(catalog: ProviderCatalog, enabled: Boolean, image: Boolean, select: (ModelRef?) -> Unit) {
    val strings = uiStrings()
    Text(strings.get(if (image) R.string.providers_image_binding else R.string.providers_chat_binding), style = MaterialTheme.typography.titleSmall)
    val active = if (image) catalog.bindings.activeImageModelRef else catalog.bindings.activeChatModelRef
    if (image) ThetaFilterChip(active == null, { select(null) }, strings.get(R.string.providers_image_none), enabled = enabled)
    catalog.providers.forEach { p ->
        val candidates = p.models.filter { if (image) it.image else it.chat }
        if (candidates.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                LlmBrandBadge(resolveProviderBrand(p.connection), size = 20.dp)
                Text(p.connection.displayName, style = MaterialTheme.typography.labelLarge)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                candidates.forEach { m ->
                    val ref = ModelRef(p.connection.providerId, m.modelId)
                    ThetaFilterChip(active == ref, { select(ref) }, m.label, enabled = enabled,
                        leadingIcon = { LlmBrandBadge(resolveModelBrand(p.connection, m), size = 16.dp, framed = false) })
                }
            }
        }
    }
}

private fun ProviderSettingsForm.providerCompat() = OpenAiChatConfig.Compat(
    maxTokensField = maxTokensField, reasoningField = reasoningField.ifEmpty { null }, replayReasoning = replayReasoning,
    streamUsage = streamUsage, explicitCacheControl = explicitCacheControl, supportsImageInput = supportsImageInput, schemaProfile = schemaProfile,
)

private fun validReasoningField(value: String): Boolean = runCatching { OpenAiChatConfig.Compat(reasoningField = value) }.isSuccess
