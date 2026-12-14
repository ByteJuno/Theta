package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import io.github.bytejuno.thetacore.chat.ChatChoiceDirectory
import io.github.bytejuno.thetacore.chat.ChatChoiceRow
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsLink
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.utils.overScrollVertical

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProviderModelSheet(
    catalog: ProviderCatalog, purpose: ModelPurpose, enabled: Boolean, busy: Boolean, error: Int?,
    close: () -> Unit, select: (ModelRef?) -> Unit, manage: (() -> Unit)? = null, sessionWindow: Long? = null,
    header: (@Composable () -> Unit)? = null,
    groupByProvider: Boolean = false,
    horizontalContentPadding: Dp = 16.dp,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    var query by rememberSaveable { mutableStateOf(String()) }
    var providerFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val enabledProviders = remember(catalog, purpose) {
        catalog.providers.filter { it.connection.enabled && it.models.any(purpose::accepts) }
    }
    val effectiveFilter = providerFilter?.takeIf { id -> enabledProviders.any { it.connection.providerId == id } }
    val choices = remember(catalog, purpose, query, effectiveFilter) { catalog.choices(purpose, query, effectiveFilter) }
    // Keep the search field mounted across filter changes, even when only one result remains.
    val searchable = remember(enabledProviders, purpose) {
        enabledProviders.sumOf { it.models.count(purpose::accepts) } > 6
    }
    val active = purpose.active(catalog)
    ThetaBottomSheet(
        onDismissRequest = close,
        skipPartiallyExpanded = true,
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding()
                .padding(horizontal = if (tokens.hyper) 0.dp else horizontalContentPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LazyColumn(
                Modifier.weight(1f, fill = false).then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
                verticalArrangement = Arrangement.spacedBy(if (tokens.hyper) 12.dp else 8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                if (header != null) item(key = -1) { header() }
                if (header == null) item { Text(strings.get(purpose.title), style = MaterialTheme.typography.titleLarge) }
                if (searchable || query.isNotEmpty()) item(key = -2) {
                    ThetaTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = CircleShape,
                        leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp)) },
                        placeholder = { Text(strings.get(R.string.providers_search)) },
                        trailingIcon = if (query.isNotEmpty()) {
                            { IconButton(onClick = { query = String() }) {
                                Icon(painterResource(R.drawable.ic_chat_remove_image),
                                    strings.get(R.string.chat_search_clear), Modifier.size(18.dp))
                            } }
                        } else null,
                    )
                }
                if (enabledProviders.size > 1) item { ProviderFilterRow(enabledProviders, effectiveFilter, enabled) { providerFilter = it } }
                if (busy) item { ThetaLinearProgress(Modifier.fillMaxWidth()) }
                error?.let { item { Text(strings.get(it), color = colors.error, style = MaterialTheme.typography.bodySmall) } }
                if (purpose == ModelPurpose.IMAGE && query.isBlank()) item {
                    ModelChoiceRow(strings.get(R.string.providers_image_none), null, active == null, enabled) { select(null) }
                }
                val groups = if (groupByProvider) choices.groupBy { it.ref.providerId }.values.toList() else listOf(choices)
                groups.forEach { group ->
                    if (groupByProvider && enabledProviders.size > 1 && group.isNotEmpty()) item {
                        val first = group.first()
                        Row(Modifier.padding(top = 8.dp, start = 4.dp).semantics { heading() },
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            LlmBrandBadge(resolveProviderBrand(first.protocol, first.baseUrl, first.provider, first.noAuth), size = 22.dp)
                            Text(first.provider, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                        }
                    }
                    items(group, key = ModelChoice::listKey) { model ->
                        val selected = active == model.ref
                        val metadata = if (groupByProvider && enabledProviders.size > 1) {
                            val session = if (selected) sessionWindow else null
                            when {
                                session != null && model.contextWindow != null -> strings.get(
                                    R.string.batch_d_model_windows, session, formatContextWindowShort(model.contextWindow))
                                session != null -> strings.get(R.string.batch_d_session_window, session)
                                model.contextWindow != null -> strings.get(R.string.batch_d_context_window, formatContextWindowShort(model.contextWindow))
                                else -> null
                            }
                        } else {
                            val provider = if (selected && sessionWindow != null)
                                strings.get(R.string.picker_provider_session_window, model.provider, sessionWindow)
                            else model.provider
                            model.contextWindow?.let { strings.get(R.string.model_picker_context, provider, formatContextWindowShort(it)) } ?: provider
                        }
                        ModelChoiceRow(model.label, metadata, selected, enabled,
                            brand = resolveModelBrand(model.ref.modelId, model.label, model.provider, model.baseUrl, model.protocol, model.noAuth)) {
                            select(model.ref)
                        }
                    }
                }
                if (choices.isEmpty() && (enabledProviders.isNotEmpty() || manage == null)) item {
                    Text(strings.get(R.string.providers_no_matches),
                        Modifier.padding(vertical = 20.dp), color = colors.onSurfaceVariant)
                }
            }
            if (manage != null) {
                ThetaTonalButton(
                    enabled = !busy,
                    onClick = manage,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                ) {
                    Text(strings.get(R.string.chat_profile_manage))
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun ModelChoiceRow(label: String, provider: String?, selected: Boolean, enabled: Boolean,
    brand: LlmBrand? = null, select: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val unselectedBg = if (tokens.hyper) {
        if (isDark) colors.surfaceContainerHigh else colors.surfaceContainerLow
    } else {
        if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    }
    if (tokens.hyper) {
        val source = remember { MutableInteractionSource() }
        WithSafeSquircle { MiuixCard(
            modifier = Modifier.fillMaxWidth().hyperPressScale(enabled, source),
            cornerRadius = tokens.cardCorner,
            colors = MiuixCardDefaults.defaultColors(
                color = unselectedBg,
                contentColor = colors.onSurface,
            ),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .selectable(selected, enabled = enabled, role = Role.RadioButton,
                        interactionSource = source, indication = null, onClick = select)
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                brand?.let { LlmBrandBadge(it, size = 30.dp) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) colors.primary else colors.onSurface,
                    )
                    provider?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                ThetaChoiceIndicator(selected, enabled)
            }
        } }
        return
    }
    Surface(
        shape = RoundedCornerShape((14 * tokens.cornerScale).dp),
        color = if (selected) colors.primaryContainer else unselectedBg,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = select)
                .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            brand?.let { LlmBrandBadge(it, size = 30.dp) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                )
                provider?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected) colors.onPrimaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                    )
                }
            }
            ThetaChoiceIndicator(selected, enabled)
        }
    }
}

@Composable
private fun ProviderFilterRow(providers: List<ConfiguredProvider>, selected: String?, enabled: Boolean, change: (String?) -> Unit) {
    val strings = uiStrings()
    val all = strings.get(R.string.provider_filter_all)
    if (providers.size > 5) {
        var open by rememberSaveable { mutableStateOf(false) }
        val current = providers.firstOrNull { it.connection.providerId == selected }
        SettingsCard {
            SettingsLink(current?.connection?.displayName ?: strings.get(R.string.model_directory_all_providers),
                strings.get(R.string.model_directory_provider_count, providers.size), enabled = enabled) { open = true }
        }
        if (open) ThetaDialog(title = strings.get(R.string.model_directory_filter), wide = true,
            onDismissRequest = { open = false }, confirmLabel = strings.get(R.string.chat_close), onConfirm = { open = false }) {
            ChatChoiceDirectory(providers, { it.connection.providerId }, { it.connection.displayName },
                R.string.model_directory_provider_search, R.string.model_directory_provider_empty,
                shortcuts = { ChatChoiceRow(all, current == null, enabled) { change(null); open = false } }) { p ->
                ChatChoiceRow(p.connection.displayName, selected == p.connection.providerId, enabled) {
                    change(p.connection.providerId)
                    open = false
                }
            }
        }
        return
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThetaFilterChip(selected == null, { change(null) }, all, enabled = enabled)
        providers.forEach { provider ->
            ThetaFilterChip(selected == provider.connection.providerId, { change(provider.connection.providerId) }, provider.connection.displayName,
                enabled = enabled, leadingIcon = { LlmBrandBadge(resolveProviderBrand(provider.connection), size = 16.dp, framed = false) })
        }
    }
}
