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
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*
import java.io.File

@Composable
internal fun CommunityModelPicker(existing: List<EnabledModel>?, close: () -> Unit,
    apply: (CommunityProvider, List<EnabledModel>) -> Unit) {
    val context = LocalContext.current
    val strings = uiStrings()
    val directory = remember(context) {
        CommunityModelDirectory(File(context.cacheDir, COMMUNITY_CACHE)) { context.assets.open(COMMUNITY_ASSET) }
    }
    var rows by remember { mutableStateOf(emptyList<CommunityProvider>()) }
    var selected by remember { mutableStateOf<CommunityProvider?>(null) }
    var query by remember { mutableStateOf(String()) }
    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(reload) {
        loading = true
        failed = false
        try {
            rows = withContext(Dispatchers.IO) { if (reload > 0) directory.refresh() else directory.offline() }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    val provider = selected
    if (provider != null) {
        val current = existing.orEmpty()
        RemoteModelImportSheet(
            ids = remember(provider) { provider.models.keys.toList() },
            added = current.map { it.modelId }.toSet(), protocol = provider.protocol,
            providerName = provider.name, endpoint = provider.endpoint, enabled = true,
            close = { selected = null }, discovered = provider.models,
            add = { apply(provider, provider.addTo(current, it, null)) },
            onAddWithReasoning = { ids, levels -> apply(provider, provider.addTo(current, ids, levels)) },
        )
        return
    }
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
