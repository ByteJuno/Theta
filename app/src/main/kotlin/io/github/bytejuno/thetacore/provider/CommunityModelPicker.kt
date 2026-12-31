package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.openai.DiscoveredModel
import io.github.bytejuno.thetacore.plugin.ProviderTemplateProtocol
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*
import java.io.File
import java.math.BigDecimal
import java.text.DateFormat
import java.util.Date

@Composable
internal fun CommunityModelPicker(existing: List<EnabledModel>?, close: () -> Unit, targetProtocol: String? = null,
    apply: (CommunityProvider, List<EnabledModel>) -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val directory = remember(context) {
        CommunityModelDirectory(File(context.cacheDir, COMMUNITY_CACHE)) { context.assets.open(COMMUNITY_ASSET) }
    }
    var catalog by remember { mutableStateOf<CommunityCatalog?>(null) }
    var selected by remember { mutableStateOf<CommunityProvider?>(null) }
    var query by remember { mutableStateOf(String()) }
    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(reload) {
        loading = true
        failed = false
        try {
            catalog = withContext(Dispatchers.IO) { if (reload > 0) directory.refresh() else directory.offline() }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    val provider = selected
    if (provider != null) {
        val current = existing.orEmpty()
        RemoteModelImportSheet(
            ids = remember(provider) { provider.models.keys.toList() },
            added = current.map { it.modelId }.toSet(), protocol = targetProtocol ?: provider.protocol,
            providerName = provider.name, endpoint = provider.endpoint, enabled = true,
            close = { selected = null }, discovered = provider.models,
            community = provider, appending = existing != null,
            add = { apply(provider, provider.addTo(current, it, null, newConnection = existing == null)) },
            onAddWithReasoning = { ids, levels -> apply(provider, provider.addTo(current, ids, levels, newConnection = existing == null)) },
        )
        return
    }
    val rows = catalog?.providers.orEmpty()
    val matches = remember(rows, query) { rows.filter { it.matches(query.trim()) } }
    ThetaBottomSheet(onDismissRequest = close, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaSheetHeader(strings.get(R.string.community_title), close)
            Text(strings.get(if (existing == null) R.string.community_hint else R.string.community_append),
                style = MaterialTheme.typography.bodySmall)
            DirectorySearch(query, true, R.string.community_filter) { query = it }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.get(R.string.community_count, matches.size), style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f).padding(vertical = 12.dp))
                ThetaTextButton(enabled = !loading, onClick = { reload++ }) { ThetaActionLabel(strings.get(R.string.community_refresh), R.drawable.ic_chat_refresh) }
            }
            catalog?.let { loaded ->
                val date = remember(loaded.updatedAt) {
                    loaded.updatedAt?.takeIf { it > 0 }?.let {
                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
                    }
                }
                val source = when (loaded.source) {
                    CatalogSource.BUNDLED -> R.string.community_bundled
                    CatalogSource.CACHED -> R.string.community_cached
                    CatalogSource.ONLINE -> R.string.community_online
                }
                Text(listOfNotNull(strings.get(source), date).joinToString(strings.get(R.string.community_separator)),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
            if (loading) ThetaLinearProgress(Modifier.fillMaxWidth())
            if (failed) Text(strings.get(R.string.community_failure), color = MaterialTheme.colorScheme.error)
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                items(matches, key = { it.id }) { row ->
                    Column(Modifier.fillMaxWidth().clickable(enabled = !loading) { selected = row }
                        .padding(vertical = 12.dp)) {
                        Text(row.name, style = MaterialTheme.typography.titleMedium)
                        Text(strings.get(R.string.providers_count, row.endpoint, row.models.size),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ModelRouteLabel(protocol: String, endpoint: String) {
    Text(uiStrings().get(R.string.model_route_label, catalogProtocol(protocol), endpoint),
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun catalogProtocol(protocol: String): String {
    val strings = uiStrings()
    return when (protocol) {
        ProviderTemplateProtocol.OPENAI_CHAT.wire -> strings.get(R.string.responses_chat)
        ProviderTemplateProtocol.OPENAI_RESPONSES.wire -> strings.get(R.string.responses_native)
        ProviderTemplateProtocol.ANTHROPIC.wire -> strings.get(R.string.anthropic_protocol)
        ProviderTemplateProtocol.GEMINI.wire -> strings.get(R.string.gemini_protocol)
        else -> protocol
    }
}

@Composable
internal fun CatalogConnectionReview(provider: CommunityProvider, protocol: String, appending: Boolean, added: Set<String>) {
    val strings = uiStrings()
    val duplicates = remember(provider, added) { provider.models.keys.count { it in added } }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(catalogProtocol(provider.protocol), style = MaterialTheme.typography.labelLarge)
        Text(provider.endpoint, style = MaterialTheme.typography.bodySmall)
        val hint = if (appending) strings.get(R.string.community_review_append, catalogProtocol(protocol), duplicates)
            else strings.get(R.string.community_review_new)
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun CatalogModelReview(details: CatalogDetails, model: DiscoveredModel) {
    val strings = uiStrings()
    val attributes = listOfNotNull(
        model.maxOutputTokens?.let { strings.get(R.string.community_output, formatContextWindowShort(it)) },
        if (model.supportsImageInput == true) strings.get(R.string.community_vision) else null,
        details.release,
    )
    if (attributes.isNotEmpty()) Text(attributes.joinToString(strings.get(R.string.community_separator)), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    details.price?.let { price ->
        val input = BigDecimal.valueOf(price.inputPerMillion).stripTrailingZeros().toPlainString()
        val output = BigDecimal.valueOf(price.outputPerMillion).stripTrailingZeros().toPlainString()
        Text(strings.get(R.string.community_rates, input, output), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
