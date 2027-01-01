package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.settings.SettingsTabBody
import io.github.bytejuno.thetacore.settings.SettingsSwitchRow
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsHeaderTextAction
import io.github.bytejuno.thetacore.settings.SettingsLink
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.settings.SettingsItemGroup
import io.github.bytejuno.thetacore.settings.SettingsGroupSpacing
import io.github.bytejuno.thetacore.settings.SettingsChoiceTiles
import io.github.bytejuno.thetacore.settings.SettingsEmptyStateCard
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.bytejuno.thetacore.*
import io.github.bytejuno.thetacore.plugin.ProviderTemplateProtocol
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.gemini.VertexEndpoint
import io.github.bytejuno.thetacore.agent.provider.openai.*
import io.github.bytejuno.thetacore.chat.*
import io.github.bytejuno.thetacore.plugin.ProviderTemplate
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaActionLabel
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSegmentedTabs
import io.github.bytejuno.thetacore.ui.theme.ThetaSubpageTransition
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecretTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandable
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import kotlinx.coroutines.*
import java.util.UUID
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.AddAction

private enum class ProviderPage { DIRECTORY, ADD, EDIT }
private enum class EditorTab(val title: Int) {
    CONNECTION(R.string.providers_connection), MODELS(R.string.providers_models), ADVANCED(R.string.providers_advanced)
}

/** Non-saveable editor: typed secrets are discarded when the page is disposed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProviderConnectionsScreen(host: ThetaApplication, onClose: () -> Unit, gateway: @Composable () -> Unit = {}) {
    val strings = uiStrings()
    val store = host.providerSettings
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf(ProviderCatalog()) }
    var community by remember { mutableStateOf(false) }
    var directoryQuery by remember { mutableStateOf(String()) }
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
    var fetched by remember { mutableStateOf<List<DiscoveredModel>>(emptyList()) }
    var custom by remember { mutableStateOf("") }
    var showSecret by remember { mutableStateOf(false) }
    var providerEnabled by remember { mutableStateOf(true) }
    var headers by remember { mutableStateOf(emptyList<HeaderDraft>()) }
    var version by remember { mutableStateOf(String()) }
    var providerExtraBody by remember { mutableStateOf(String()) }
    var remoteSheet by remember { mutableStateOf(false) }
    var deleteConfirmation by remember { mutableStateOf(false) }
    var testingConnection by remember { mutableStateOf(false) }
    var testCount by remember { mutableStateOf<Int?>(null) }
    var testLatency by remember { mutableLongStateOf(0L) }
    var testFailure by remember { mutableStateOf<Int?>(null) }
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
    var vertexDraft by remember { mutableStateOf<VertexDraft?>(null) }
    fun edit(provider: ConfiguredProvider?) {
        vertexDraft = null
        page = ProviderPage.EDIT
        tab = EditorTab.CONNECTION
        error = null
        saved = false
        editor = provider; custom = ""; secret = ""; fetched = emptyList(); selectedModel = null; templateSource = null
        protocol = provider?.connection?.protocol ?: ProviderTemplateProtocol.OPENAI_CHAT.wire
        models = provider?.models.orEmpty()
        showSecret = false; remoteSheet = false; deleteConfirmation = false
        testCount = null; testFailure = null
        providerEnabled = provider?.connection?.enabled ?: true
        headers = provider?.connection?.customHeaders?.map { HeaderDraft(key = it.key, value = it.value) }.orEmpty()
        version = provider?.connection?.anthropicVersion.orEmpty()
        providerExtraBody = provider?.connection?.extraBodyJson.orEmpty()
        form = provider?.let { p ->
            val c = p.connection
            val m = p.models.first()
            ProviderSettingsForm.loaded(OpenAiProviderSettings(c.providerId, c.baseUrl, m.modelId, compat = c.compat))
                .copy(profileId = c.providerId, profileName = c.displayName, noAuth = c.noAuth, savedNoAuth = c.noAuth)
        } ?: ProviderSettingsForm()
    }
    fun home() {
        secret = ""; showSecret = false; headers = emptyList(); selectedModel = null; remoteSheet = false
        page = ProviderPage.DIRECTORY
        replacing = false
        saved = false
        error = null
    }
    val editable = !loading && !busy && !testingConnection && (!unreadable || replacing)
    val headerValidation = validateHeaderDrafts(headers)
    val versionValid = validVersionDraft(version)
    val providerExtraValid = validExtraBodyDraft(providerExtraBody, protocol, form.reasoningField.ifBlank { null })
    val vertex = vertexDraft ?: if (protocol == ProviderTemplateProtocol.GEMINI.wire)
        VertexEndpoint.parse(form.endpoint)?.let(::VertexDraft) else null
    fun changeVertex(next: VertexDraft) {
        if (next == vertex) return
        vertexDraft = next
        form = form.copy(endpoint = next.endpoint?.baseUrl.orEmpty(), noAuth = false)
        secret = ""
        showSecret = false
        fetched = emptyList()
    }
    val savedModels = remember(editor) { editor?.models.orEmpty().associateBy { it.modelId } }
    val reuseKey = !form.noAuth && secret.isEmpty() && editor != null
    val needsRouteKey = reuseKey && models.any { it.needsNewKey(form.endpoint.trim(), savedModels[it.modelId]) }
    val routesValid = models.all { it.routeAllowed(protocol, form.endpoint.trim(), form.noAuth) }
    val connectionValid = (vertex == null || vertex.endpoint != null) && headerValidation.headers != null && versionValid && providerExtraValid && form.canTest(secret)
    LaunchedEffect(form.endpoint, secret, protocol, headers, version, form.noAuth) {
        testCount = null; testFailure = null
    }
    fun fetchRemote(openSheet: Boolean) {
        if (vertex != null) return
        val validated = headerValidation.headers ?: return
        testingConnection = true; testCount = null; testFailure = null
        scope.launch {
            val start = System.nanoTime()
            try {
                val catalogModels = store.fetchModelCatalog(form.endpoint, secret, form.profileId, form.noAuth, protocol, validated, version)
                fetched = catalogModels
                models = backfillDiscoveredModelMetadata(models, catalogModels.associateBy { it.id })
                testLatency = (System.nanoTime() - start) / 1_000_000
                testCount = catalogModels.size
                remoteSheet = openSheet
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: ProviderSettingsException) { testFailure = providerFailureText(failure.failure) }
            catch (failure: ModelsRequestException) { testFailure = modelsFailureText(failure.failure) }
            catch (_: Exception) { testFailure = R.string.chat_provider_failed }
            finally { testingConnection = false }
        }
    }
    var lastEditTitle by remember { mutableStateOf<String?>(null) }
    SideEffect { editor?.connection?.displayName?.let { lastEditTitle = it } }
    ThetaSubpageTransition(
        targetState = page,
        depthOf = { if (it == ProviderPage.DIRECTORY) 0 else 1 },
    ) { activePage ->
        SettingsPage(
            onBack = { if (activePage == ProviderPage.DIRECTORY) onClose() else home() }, canGoBack = !busy && !testingConnection,
            title = when (activePage) {
                ProviderPage.DIRECTORY -> strings.get(R.string.providers_title)
                ProviderPage.ADD -> strings.get(R.string.providers_add)
                ProviderPage.EDIT -> editor?.connection?.displayName ?: lastEditTitle ?: strings.get(R.string.providers_add)
            },
            headerAction = {
                if (activePage == ProviderPage.DIRECTORY && !unreadable && catalog.providers.isNotEmpty()) {
                    AddAction(R.string.providers_add, enabled = editable) {
                        page = ProviderPage.ADD; saved = false
                    }
                }
                if (activePage == ProviderPage.EDIT) {
                if (models.isEmpty() && tab != EditorTab.MODELS) {
                    SettingsHeaderTextAction(strings.get(R.string.provider_open_models), enabled = editable) {
                        tab = EditorTab.MODELS
                    }
                } else {
                    val canSave = editable && models.isNotEmpty() && form.endpoint.isNotBlank() &&
                        form.profileName.isNotBlank() && connectionValid && routesValid && !needsRouteKey
                    SettingsHeaderTextAction(strings.get(R.string.chat_save), enabled = canSave, emphasized = true) {
                        operate {
                            val connection = form.draftConnection(protocol, requireNotNull(headerValidation.headers), version, providerEnabled, providerExtraBody)
                                .copy(providerId = form.profileId ?: UUID.randomUUID().toString())
                            catalog = withContext(Dispatchers.IO) {
                                store.saveProvider(connection, models, if (connection.noAuth) "" else secret, replacing)
                            }
                            unreadable = false
                            home()
                            saved = true
                        }
                    }
                }
            }
        },
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SettingsGroupSpacing)) {
                if (loading || busy) ThetaLinearProgress(Modifier.fillMaxWidth())
                error?.let { Text(strings.get(it), color = MaterialTheme.colorScheme.error) }
                if (saved) Text(strings.get(R.string.settings_provider_saved))
                if (unreadable || error == R.string.providers_recovered) {
                    ThetaActionGroup {
                        ThetaTextButton(enabled = !busy, onClick = { scope.launch { reload() } }) {
                            ThetaActionLabel(strings.get(R.string.chat_provider_reload), R.drawable.ic_chat_refresh)
                        }
                        if (unreadable) ThetaTextButton(enabled = !busy, onClick = { consent = true }) {
                            ThetaActionLabel(strings.get(R.string.chat_provider_reenter), R.drawable.ic_chat_edit)
                        }
                    }
                }
                if (replacing) Text(strings.get(R.string.providers_replace_warning), color = MaterialTheme.colorScheme.error)
                when (activePage) {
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
                        ChatGptAccountCard(host.chatGpt, editable)
                        if (catalog.providers.isNotEmpty()) SettingsSectionTitle(strings.get(R.string.providers_saved))
                        if (catalog.providers.isEmpty()) SettingsEmptyStateCard(
                            icon = R.drawable.ic_chat_model,
                            title = strings.get(R.string.providers_saved),
                            message = strings.get(R.string.providers_empty),
                            actionLabel = strings.get(R.string.providers_add),
                            actionEnabled = editable,
                            onAction = { page = ProviderPage.ADD; saved = false },
                        )
                        if (catalog.providers.size > 5 || directoryQuery.isNotEmpty()) {
                            DirectorySearch(directoryQuery, editable, R.string.providers_search) { directoryQuery = it }
                        }
                        val matches = remember(catalog, directoryQuery) { catalog.providers.providerResults(directoryQuery) }
                        if (matches.isEmpty() && catalog.providers.isNotEmpty()) Text(strings.get(R.string.model_directory_provider_empty))
                        SettingsItemGroup(matches.size) { index ->
                            val p = matches[index]
                            SettingsLink(if (p.connection.enabled) p.connection.displayName else strings.get(R.string.provider_disabled_name, p.connection.displayName),
                                strings.get(R.string.providers_count, p.connection.baseUrl.toUri().host.orEmpty(), p.models.size),
                                leadingContent = { LlmBrandBadge(resolveProviderBrand(p.connection), size = 24.dp, framed = false) },
                                enabled = editable) { edit(p) }
                        }
                    }
                    ProviderPage.ADD -> {
                        ThetaTonalButton(enabled = editable, onClick = { community = true }) {
                            Text(strings.get(R.string.community_title))
                        }
                        ThetaSecondaryButton(enabled = editable, onClick = { edit(null) }) { Text(strings.get(R.string.providers_custom)) }
                        if (editable) gateway()
                        BuiltinProviderCategory.entries.forEach { category ->
                            val presets = BuiltinProviderPresets.all.filter { it.category == category }
                            SettingsSectionTitle(strings.get(category.label))
                            SettingsItemGroup(presets.size) { index ->
                                val preset = presets[index]
                                SettingsLink(strings.get(preset.displayNameRes),
                                    strings.get(R.string.providers_count, preset.baseUrl.toUri().host.orEmpty(), preset.starterModels.size),
                                    leadingContent = { LlmBrandBadge(preset.brand, size = 24.dp, framed = false) }, enabled = editable) {
                                    edit(null)
                                    protocol = preset.protocol
                                    form = ProviderSettingsForm(profileName = strings.get(preset.displayNameRes), endpoint = preset.baseUrl, noAuth = preset.noAuth).withCompat(preset.compat)
                                    models = preset.models()
                                }
                            }
                        }
                        if (templates.isNotEmpty()) SettingsSectionTitle(strings.get(R.string.provider_plugin_templates))
                        templates.forEach { t ->
                            SettingsCard {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        LlmBrandBadge(resolveProviderBrand(t.protocol.wire, t.host, t.name), size = 24.dp, framed = false)
                                        Text(t.name, style = MaterialTheme.typography.titleSmall)
                                    }
                                    Text(strings.get(R.string.chat_provider_template_source, t.pluginName))
                                    Text(strings.get(R.string.chat_provider_template_host, t.host))
                                    if (t.authorUnverified) Text(strings.get(R.string.chat_provider_template_unverified), color = MaterialTheme.colorScheme.error)
                                    if (!t.supported) Text(strings.get(R.string.chat_provider_template_unsupported, t.protocol.wire))
                                    else ThetaTextButton(enabled = editable, onClick = {
                                        edit(null)
                                        protocol = t.protocol.wire
                                        // Copy through the same validated, key-free template projection used by #135.
                                        form = ProviderSettingsForm(endpoint = t.baseUrl, profileName = t.name)
                                        val c = t.compat ?: OpenAiChatConfig.Compat()
                                        form = form.copy(explicitCacheControl = c.explicitCacheControl, maxTokensField = c.maxTokensField,
                                            streamUsage = c.streamUsage, reasoningField = c.reasoningField.orEmpty(), replayReasoning = c.replayReasoning,
                                            supportsImageInput = c.supportsImageInput, schemaProfile = c.schemaProfile)
                                        fetched = t.models.map {
                                            DiscoveredModel(
                                                id = it.id,
                                                displayName = it.displayName,
                                                contextWindow = it.contextWindow?.takeIf { w -> w in MIN_CONTEXT_WINDOW.toLong()..MAX_CONTEXT_WINDOW.toLong() }?.toInt(),
                                            )
                                        }; templateSource = t
                                    }) { Text(strings.get(R.string.chat_provider_template_use)) }
                                }
                            }
                        }
                    }
                    ProviderPage.EDIT -> {
                        val tabs = EditorTab.entries
                        ThetaSegmentedTabs(
                            labels = tabs.map { strings.get(it.title) },
                            selectedIndex = tabs.indexOf(tab).coerceAtLeast(0),
                            onSelect = { tab = tabs[it] },
                            enabled = editable,
                            contentPadding = PaddingValues(vertical = 4.dp),
                        )
                        SettingsTabBody(tab) {
                            when (tab) {
                                EditorTab.CONNECTION -> {
                                    SettingsCard {
                                        SettingsSwitchRow(strings.get(R.string.provider_enabled), providerEnabled, { providerEnabled = it }, enabled = editable)
                                        SettingsCardDivider()
                                        Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset)) {
                                            ThetaTextField(form.profileName, { form = form.withProfileName(it) }, enabled = editable,
                                                label = { Text(strings.get(R.string.providers_name)) }, modifier = Modifier.fillMaxWidth())
                                        }
                                    }
                                    if (vertex == null) ProviderProtocolChoice(protocol, editable) {
                                        if (protocol != it && isNativeProtocol(it)) {
                                            form = form.copy(noAuth = false)
                                            val chatOnly = it == ProviderTemplateProtocol.ANTHROPIC.wire
                                            models = models.map { model ->
                                                if (model.protocolOverride != null) model
                                                else model.forProtocolChange(it).copy(chat = model.chat || chatOnly, image = model.image && !chatOnly)
                                            }
                                        }
                                        protocol = it
                                        fetched = emptyList()
                                    }
                                    SettingsCard {
                                        Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset),
                                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                            val invalidEndpoint = form.endpoint.isNotBlank() && form.targetHost == null
                                            if (vertex != null) VertexFields(vertex, editable, ::changeVertex)
                                            else ThetaTextField(form.endpoint, {
                                                if (protocol == ProviderTemplateProtocol.GEMINI.wire && VertexEndpoint.parse(it) != null) {
                                                    secret = ""
                                                    showSecret = false
                                                }
                                                form = form.copy(endpoint = it)
                                                fetched = emptyList()
                                            }, enabled = editable,
                                                isError = invalidEndpoint,
                                                label = { Text(strings.get(R.string.chat_endpoint)) },
                                                supportingText = when {
                                                    invalidEndpoint -> ({ Text(strings.get(R.string.providers_url_invalid_inline), color = MaterialTheme.colorScheme.error) })
                                                    form.targetHost != null -> ({ Text(strings.get(R.string.chat_provider_target_host, requireNotNull(form.targetHost)), color = MaterialTheme.colorScheme.primary) })
                                                    else -> null
                                                },
                                                modifier = Modifier.fillMaxWidth())
                                            templateSource?.let {
                                                Text(strings.get(R.string.chat_provider_template_copy_notice, it.pluginName),
                                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                if (it.authorUnverified) Text(strings.get(R.string.chat_provider_template_unverified),
                                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                        if (protocol !in setOf(ProviderTemplateProtocol.ANTHROPIC.wire, ProviderTemplateProtocol.GEMINI.wire)) {
                                            SettingsCardDivider()
                                            SettingsSwitchRow(strings.get(R.string.chat_provider_no_auth), form.noAuth, {
                                                form = form.copy(noAuth = it); secret = ""; showSecret = false; fetched = emptyList()
                                            }, enabled = editable)
                                        }
                                        if (!form.noAuth || protocol == ProviderTemplateProtocol.ANTHROPIC.wire) {
                                            SettingsCardDivider()
                                            Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset),
                                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                                if (!form.noAuth) ThetaSecretTextField(
                                                    value = secret,
                                                    onValueChange = { secret = it; fetched = emptyList() },
                                                    visible = showSecret,
                                                    onToggleVisible = { showSecret = !showSecret },
                                                    toggleDescription = strings.get(if (showSecret) R.string.provider_key_hide else R.string.provider_key_show),
                                                    enabled = editable,
                                                    label = { Text(strings.get(if (vertex?.express == false) R.string.vertex_token else R.string.chat_key)) },
                                                    supportingText = {
                                                        Text(strings.get(when {
                                                            form.canReuseKey -> R.string.providers_key_reuse
                                                            form.saved == null -> R.string.providers_key_initial_hint
                                                            else -> R.string.chat_provider_new_key
                                                        }))
                                                    },
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                                if (protocol == ProviderTemplateProtocol.ANTHROPIC.wire) ThetaTextField(version, { version = it; fetched = emptyList() },
                                                    enabled = editable, isError = !versionValid, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                                    label = { Text(strings.get(R.string.provider_anthropic_version)) },
                                                    supportingText = { Text(strings.get(if (versionValid) R.string.provider_anthropic_version_hint else R.string.provider_version_invalid)) })
                                            }
                                        }
                                        SettingsCardDivider()
                                        Column(Modifier.fillMaxWidth().padding(horizontal = LocalThetaThemeTokens.current.pageInset, vertical = 6.dp)) {
                                            ProviderHeadersSection(headers, editable) { headers = it; fetched = emptyList() }
                                        }
                                    }
                                    SettingsCard {
                                        Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (vertex != null) {
                                                Text(strings.get(R.string.vertex_models_hint), style = MaterialTheme.typography.bodySmall)
                                                ThetaSecondaryButton(modifier = Modifier.fillMaxWidth(), enabled = editable, onClick = { tab = EditorTab.MODELS }) {
                                                    Text(strings.get(R.string.provider_open_models))
                                                }
                                            } else ThetaSecondaryButton(modifier = Modifier.fillMaxWidth(), enabled = editable && connectionValid, onClick = { fetchRemote(false) }) {
                                                Text(strings.get(if (testingConnection) R.string.provider_test_testing else R.string.provider_test_connection))
                                            }
                                            testCount?.let {
                                                Text(strings.get(R.string.provider_test_success, it), color = MaterialTheme.colorScheme.primary)
                                                Text(strings.get(R.string.model_probe_latency, testLatency), style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            testFailure?.let {
                                                Text(strings.get(R.string.provider_test_failure, strings.get(it)),
                                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                            }
                                            if (editor != null) {
                                                SettingsCardDivider(insetStart = 0.dp)
                                                ThetaTextButton(
                                                    modifier = Modifier.align(Alignment.CenterHorizontally),
                                                    enabled = editable,
                                                    contentColor = MaterialTheme.colorScheme.error,
                                                    onClick = { deleteConfirmation = true },
                                                ) { Text(strings.get(R.string.providers_delete)) }
                                            }
                                        }
                                    }
                                }
                                EditorTab.ADVANCED -> {
                                    if (hasCompatOptions(protocol)) {
                                        SettingsSectionTitle(strings.get(R.string.providers_defaults))
                                        SettingsCard {
                                            Column(Modifier.fillMaxWidth().padding(horizontal = LocalThetaThemeTokens.current.pageInset, vertical = 8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                if (protocol == ProviderTemplateProtocol.OPENAI_CHAT.wire) ProviderCompat(form.providerCompat(), editable) { form = form.withCompat(it) }
                                                else ResponsesCompat(form.providerCompat(), editable) { form = form.withCompat(it) }
                                            }
                                        }
                                    }
                                    CustomBodyEditorCard(
                                        value = providerExtraBody,
                                        protocol = protocol,
                                        reasoningField = form.reasoningField.ifBlank { null },
                                        hintRes = R.string.provider_extra_body_hint,
                                        enabled = editable,
                                        onChange = { providerExtraBody = it },
                                    )
                                }
                                EditorTab.MODELS -> {
                                    if (needsRouteKey || !routesValid) {
                                        Text(strings.get(if (routesValid) R.string.model_route_key else R.string.model_route_invalid),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    }
                                    SettingsSectionTitle(strings.get(R.string.providers_fetch_section_title))
                                    SettingsCard {
                                        Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            if (vertex != null) Text(strings.get(R.string.vertex_models_hint), style = MaterialTheme.typography.bodySmall)
                                            else ThetaSecondaryButton(modifier = Modifier.fillMaxWidth(), enabled = editable && connectionValid, onClick = { fetchRemote(true) }) {
                                                Text(strings.get(R.string.chat_models_fetch))
                                            }
                                            if (testingConnection) ThetaLinearProgress(Modifier.fillMaxWidth())
                                            testFailure?.let {
                                                Text(strings.get(R.string.provider_test_failure, strings.get(it)),
                                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                            }
                                            ThetaSecondaryButton(modifier = Modifier.fillMaxWidth(), enabled = editable,
                                                onClick = { community = true }) { Text(strings.get(R.string.community_title)) }
                                            if (fetched.isNotEmpty()) ThetaSecondaryButton(modifier = Modifier.fillMaxWidth(), enabled = editable, onClick = { remoteSheet = true }) {
                                                Text(strings.get(R.string.model_remote_title))
                                            }
                                        }
                                    }
                                    SettingsSectionTitle(strings.get(R.string.providers_manual_add_title))
                                    SettingsCard {
                                        Column(Modifier.fillMaxWidth().padding(LocalThetaThemeTokens.current.pageInset),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            ThetaTextField(custom, { custom = it }, enabled = editable, label = { Text(strings.get(R.string.providers_model_id_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                            if (models.size >= PROVIDER_MODEL_LIMIT) Text(strings.get(R.string.model_directory_full, PROVIDER_MODEL_LIMIT),
                                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            ThetaTonalButton(modifier = Modifier.fillMaxWidth(), enabled = editable && custom.isNotBlank() && custom.length <= 256 &&
                                                (models.size < PROVIDER_MODEL_LIMIT || models.any { it.modelId == custom.trim() }), onClick = {
                                                val trimmed = custom.trim()
                                                if (models.none { it.modelId == trimmed }) {
                                                    models = models + buildImportedModel(trimmed, fetched.firstOrNull { it.id == trimmed }, templateSource)
                                                }
                                                selectedModel = trimmed; custom = ""
                                            }) { Text(strings.get(R.string.providers_add_model)) }
                                        }
                                    }
                                    ConfiguredModelRows(models, catalog, editor?.connection?.providerId, protocol, form.profileName, form.endpoint, form.noAuth, editable,
                                        edit = { selectedModel = it }, change = { models = it })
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
    if (community) {
        CommunityModelPicker(if (page == ProviderPage.ADD) null else models, close = { community = false },
            targetProtocol = protocol.takeUnless { page == ProviderPage.ADD }) { provider, next ->
            if (page == ProviderPage.ADD) {
                edit(null)
                protocol = provider.protocol
                val draft = ProviderSettingsForm(profileName = provider.name, endpoint = provider.endpoint)
                form = provider.preset?.let { draft.withCompat(it.compat) } ?: draft
            }
            models = next
            community = false
        }
    }
    if (remoteSheet) {
        val discoveredById = remember(fetched) { fetched.associateBy { it.id } }
        RemoteModelImportSheet(
            ids = fetched.map { it.id },
            added = models.map { it.modelId }.toSet(),
            protocol = protocol,
            providerName = form.profileName,
            endpoint = form.endpoint,
            enabled = editable,
            discovered = discoveredById,
            close = { remoteSheet = false },
            add = { ids ->
                models = models + ids.filter { id -> models.none { it.modelId == id } }
                    .map { buildImportedModel(it, discoveredById[it], templateSource) }
                remoteSheet = false
            },
            onAddWithReasoning = { ids, reasoningLevels ->
                models = models + ids.filter { id -> models.none { it.modelId == id } }
                    .map { buildImportedModel(it, discoveredById[it], templateSource, overrideReasoningLevels = reasoningLevels) }
                remoteSheet = false
            },
        )
    }
    selectedModel?.let { id -> models.firstOrNull { it.modelId == id }?.let { model -> key(id) {
        val pricingState by host.usagePricing.state.collectAsState()
        val resolvedPrice = remember(pricingState, form.profileId, model.modelId) {
            host.usagePricing.resolve(form.profileId, model.modelId)
        }
        val hasCustomPrice = remember(pricingState, form.profileId, model.modelId) {
            host.usagePricing.hasCustomOverride(form.profileId, model.modelId)
        }
        val referencePrices = remember(pricingState) {
            host.usagePricing.referenceCatalog(pricingState)
        }
        ModelEditSheet(model, protocol, form.profileName, form.endpoint, form.providerCompat(), editable,
            canProbe = connectionValid && form.profileName.isNotBlank(),
            noAuth = form.noAuth, allowOverrides = vertex == null, saved = savedModels[id], reuseKey = reuseKey,
            suggestedContextWindow = resolveAutoContextWindow(model.modelId, fetched.firstOrNull { it.id == model.modelId }),
            resolvedPrice = resolvedPrice,
            hasCustomPrice = hasCustomPrice,
            referencePrices = referencePrices,
            onSavePrice = { price -> host.usagePricing.saveCustomPrice(form.profileId, model.modelId, price) },
            onClearPrice = { host.usagePricing.clearCustomPrice(form.profileId, model.modelId) },
            probe = { draft -> ModelCapabilityProbe.probe(store.snapshotForModelProbe(
                form.draftConnection(protocol, requireNotNull(headerValidation.headers), version, providerEnabled, providerExtraBody), draft, secret, form.profileId)) },
            close = { selectedModel = null },
            save = { next -> models = models.map { if (it.modelId == id) next else it }; selectedModel = null },
            remove = { models = models.filterNot { it.modelId == id }; selectedModel = null })
    } } }
    if (deleteConfirmation) editor?.let { current -> ThetaConfirmDialog(
        title = strings.get(R.string.provider_delete_title),
        message = strings.get(R.string.provider_delete_message, current.connection.displayName),
        confirmLabel = strings.get(R.string.provider_delete_confirm), dismissLabel = strings.get(R.string.chat_close),
        destructive = true, confirmEnabled = editable,
        onConfirm = { deleteConfirmation = false; operate {
            catalog = withContext(Dispatchers.IO) { store.deleteProvider(current.connection.providerId) }; home()
        } }, onDismiss = { deleteConfirmation = false },
    ) }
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
internal fun ProviderExpandRow(label: String, expanded: Boolean, enabled: Boolean, brand: LlmBrand? = null, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hyper = LocalThetaThemeTokens.current.hyper
    val strings = uiStrings()
    val description = strings.get(if (expanded) R.string.system_settings_expanded else R.string.system_settings_collapsed)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .thetaPress(enabled, source)
            .semantics { stateDescription = description }
            .clickable(enabled = enabled, role = Role.Button, interactionSource = source,
                indication = if (hyper) null else androidx.compose.material3.ripple(), onClick = onClick)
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
internal fun ProviderCheck(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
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
internal fun ProviderCompat(value: OpenAiChatConfig.Compat, enabled: Boolean, change: (OpenAiChatConfig.Compat) -> Unit) {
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
        SettingsChoiceTiles(
            choices = OutputTokenField.entries.map { it.wire to strings.get(it.label) },
            selected = value.maxTokensField, enabled = enabled, minimum = 132.dp,
        ) { change(next(maxTokensField = it)) }
        ProviderCheck(strings.get(R.string.chat_compat_cache), value.explicitCacheControl, enabled) { change(next(cache = it)) }
        ProviderCheck(strings.get(R.string.chat_compat_usage), value.streamUsage, enabled) { change(next(streamUsage = it)) }
        ProviderCheck(strings.get(R.string.chat_compat_image_input), value.supportsImageInput, enabled) { change(next(images = it)) }
        ThetaTextField(value.reasoningField.orEmpty(), { if (it.isEmpty() || validReasoningField(it)) change(next(reasoningField = it.ifEmpty { null }, replayReasoning = value.replayReasoning && it.isNotEmpty())) },
            enabled = enabled, label = { Text(strings.get(R.string.chat_compat_reasoning)) }, modifier = Modifier.fillMaxWidth())
        ProviderCheck(strings.get(R.string.chat_compat_replay), value.replayReasoning, enabled && value.reasoningField != null) { change(next(replayReasoning = it)) }
        Text(strings.get(R.string.providers_schema))
        SettingsChoiceTiles(
            choices = SchemaProfile.entries.map { it to strings.get(it.label) },
            selected = value.schemaProfile, enabled = enabled, minimum = 132.dp,
        ) { change(next(schema = it)) }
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
    catalog.providers.filter { it.connection.enabled }.forEach { p ->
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

private fun validReasoningField(value: String): Boolean = runCatching { OpenAiChatConfig.Compat(reasoningField = value) }.isSuccess
