package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.ui.theme.ThetaBottomSheet
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaChoiceIndicator
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaTonalButton
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.basic.Card as MiuixCard
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.utils.overScrollVertical

internal enum class ModelPurpose(val title: Int) {
    CHAT(R.string.providers_chat_binding), IMAGE(R.string.providers_image_binding);

    fun active(catalog: ProviderCatalog) = when (this) {
        CHAT -> catalog.bindings.activeChatModelRef
        IMAGE -> catalog.bindings.activeImageModelRef
    }
}

internal data class ModelChoice(val ref: ModelRef, val label: String, val provider: String)

internal fun ProviderCatalog.choices(purpose: ModelPurpose, query: String): List<ModelChoice> {
    val search = query.trim()
    return providers.flatMap { (connection, models) ->
        models.filter { if (purpose == ModelPurpose.CHAT) it.chat else it.image }
            .filter { model -> listOf(connection.displayName, model.label, model.modelId).any { it.contains(search, ignoreCase = true) } }
            .map { ModelChoice(ModelRef(connection.providerId, it.modelId), it.label, connection.displayName) }
    }.sortedByDescending { it.ref == purpose.active(this) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProviderModelSheet(
    catalog: ProviderCatalog, purpose: ModelPurpose, enabled: Boolean, busy: Boolean, error: Int?,
    close: () -> Unit, select: (ModelRef?) -> Unit, manage: (() -> Unit)? = null, sessionWindow: Long? = null,
    header: (@Composable () -> Unit)? = null,
    groupByProvider: Boolean = false,
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val tokens = LocalThetaThemeTokens.current
    val fieldBg = if (isDark) colors.surfaceContainer else colors.surfaceContainerLowest
    var query by rememberSaveable { mutableStateOf("") }
    val choices = remember(catalog, purpose, query) { catalog.choices(purpose, query) }
    val active = purpose.active(catalog)
    ThetaBottomSheet(
        onDismissRequest = close,
        skipPartiallyExpanded = true,
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LazyColumn(
                Modifier.weight(1f, fill = false).then(if (tokens.hyper) Modifier.overScrollVertical() else Modifier),
                verticalArrangement = Arrangement.spacedBy(if (tokens.hyper) 12.dp else 8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                if (header != null) item { header() }
                item { Text(strings.get(purpose.title), style = MaterialTheme.typography.titleLarge) }
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = CircleShape,
                        leadingIcon = { Icon(painterResource(R.drawable.ic_chat_search), null, Modifier.size(18.dp)) },
                        placeholder = { Text(strings.get(R.string.providers_search)) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = fieldBg,
                            unfocusedContainerColor = fieldBg,
                            focusedBorderColor = if (tokens.hyper) colors.primary else colors.primary,
                            unfocusedBorderColor = if (tokens.hyper) Color.Transparent else colors.outlineVariant,
                        ),
                    )
                }
                if (busy) item { ThetaLinearProgress(Modifier.fillMaxWidth()) }
                error?.let { item { Text(strings.get(it), color = colors.error, style = MaterialTheme.typography.bodySmall) } }
                if (purpose == ModelPurpose.IMAGE && query.isBlank()) item {
                    ModelChoiceRow(strings.get(R.string.providers_image_none), null, active == null, enabled) { select(null) }
                }
                val groups = if (groupByProvider) choices.groupBy { it.ref.providerId }.values.toList() else listOf(choices)
                groups.forEach { group ->
                    if (groupByProvider && groups.size > 1 && group.isNotEmpty()) item {
                        Text(group.first().provider, Modifier.padding(top = 8.dp, start = 4.dp).semantics { heading() },
                            style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                    }
                    items(group) { model ->
                        val selected = active == model.ref
                        val metadata = if (selected && sessionWindow != null)
                            strings.get(R.string.picker_provider_session_window, model.provider, sessionWindow)
                        else model.provider
                        ModelChoiceRow(model.label, metadata, selected, enabled) { select(model.ref) }
                    }
                }
                if (choices.isEmpty()) item {
                    Text(strings.get(R.string.providers_no_matches),
                        Modifier.padding(vertical = 20.dp), color = colors.onSurfaceVariant)
                }
            }
            if (manage != null) {
                if (tokens.hyper) {
                    ThetaTonalButton(
                        enabled = !busy,
                        onClick = manage,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    ) {
                        Text(strings.get(R.string.chat_profile_manage))
                    }
                } else {
                    FilledTonalButton(
                        enabled = !busy,
                        onClick = manage,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    ) {
                        Text(strings.get(R.string.chat_profile_manage))
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun ModelChoiceRow(label: String, provider: String?, selected: Boolean, enabled: Boolean, select: () -> Unit) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val unselectedBg = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest
    if (tokens.hyper) {
        MiuixCard(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = tokens.cardCorner,
            colors = MiuixCardDefaults.defaultColors(
                color = unselectedBg,
                contentColor = colors.onSurface,
            ),
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = select)
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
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
        }
        return
    }
    Surface(
        shape = RoundedCornerShape((14 * tokens.cornerScale).dp),
        color = if (selected) colors.primaryContainer else unselectedBg,
        border = BorderStroke(
            width = if (selected) 1.2.dp else 0.7.dp,
            color = if (selected) colors.primary else colors.outlineVariant.copy(alpha = 0.7f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = select)
                .heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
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
