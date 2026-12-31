package io.github.bytejuno.thetacore.plugin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.UiText
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsHeaderTextAction
import io.github.bytejuno.thetacore.settings.SettingsHintText
import io.github.bytejuno.thetacore.settings.SettingsPage
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import io.github.bytejuno.thetacore.ui.plugins.PluginCard
import io.github.bytejuno.thetacore.ui.plugins.PluginIconSpec
import io.github.bytejuno.thetacore.ui.plugins.PluginLinkRow
import io.github.bytejuno.thetacore.ui.plugins.PluginPackageHeading
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import io.github.bytejuno.thetacore.ui.theme.thetaSelectionMotion
import io.github.bytejuno.thetacore.uiFailure
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException

/** Only filenames and one bounded entry live in Compose; all validation/IO runs in the manager. */
@Composable
internal fun PluginDataPage(manager: PluginManager, page: ManagedPluginData, onBack: () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val activeMarket = manager.peekMarket()
    var cachedCompanion by remember(context) { mutableStateOf(io.github.bytejuno.thetacore.plugin.market.CachedMarketCompanion()) }
    LaunchedEffect(activeMarket, context) {
        if (activeMarket != null) {
            runCatching { activeMarket.hydrateCachedIndex() }
        } else {
            cachedCompanion = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                io.github.bytejuno.thetacore.plugin.market.loadCachedMarketCompanion(context)
            }
        }
    }
    val dataId = page.selection.manifest.id
    val dataIconPreview = activeMarket?.stats?.get(dataId)?.iconBase64 ?: cachedCompanion.icons[dataId]
    val dataLocales = activeMarket?.stats?.get(dataId)?.locales?.takeIf { it.isNotEmpty() } ?: cachedCompanion.locales[dataId]
    val displayName = resolvePluginDisplayName(
        page.selection.manifest.name, page.selection.manifest.locales, dataLocales, strings.locale,
    )
    val displaySummary = resolvePluginDisplaySummary(
        page.selection.manifest.summary, page.selection.manifest.locales, dataLocales, strings.locale,
    )
    var path by remember(page) { mutableStateOf<String?>(null) }
    var content by remember(page, path) { mutableStateOf<PluginDataContent?>(null) }
    var error by remember(page, path) { mutableStateOf<UiText?>(null) }
    LaunchedEffect(page, path) {
        try { content = manager.readDataPage(page, path) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = uiFailure(e) }
    }
    // Revocation hides retained text in the same composition; an old page never switches version.
    if (!manager.isDataPageActive(page)) return
    val currentPath = path
    SettingsPage(
        title = displayName,
        onBack = { if (currentPath != null) path = null else onBack() },
        headerAction = {
            if (currentPath != null) {
                SettingsHeaderTextAction(strings.get(R.string.files)) { path = null }
            }
        },
    ) {
        PluginCard {
            PluginPackageHeading(
                strings.get(R.string.package_name_version, displayName, page.selection.manifest.version),
                page.selection.manifest.id,
                PluginIconSpec.data(page.selection.manifest.id, page.selection, preview = dataIconPreview),
            )
            if (!displaySummary.isNullOrBlank()) {
                Text(
                    displaySummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        SettingsHintText(strings.get(R.string.data_plain_text_notice))
        Column(Modifier.thetaSelectionMotion(currentPath.orEmpty()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            error?.let {
                Text(
                    strings.get(it),
                    Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                )
            }
            if (content == null && error == null) ThetaLinearProgress(Modifier.fillMaxWidth())
            if (currentPath == null) {
                val paths = content?.paths.orEmpty()
                if (paths.isNotEmpty()) {
                    SettingsSectionTitle(strings.get(R.string.files))
                    PluginCard {
                        paths.forEachIndexed { index, name ->
                            if (index > 0) SettingsCardDivider(insetStart = 36.dp)
                            PluginLinkRow(title = name, icon = R.drawable.ic_chat_file) { path = name }
                        }
                    }
                }
            } else {
                SettingsSectionTitle(currentPath)
                // Chunk long lines too, so a 1 MiB entry is not a single text layout.
                val chunks = remember(content) { content?.text?.chunked(4096).orEmpty() }
                if (chunks.isNotEmpty()) PluginCard {
                    SelectionContainer {
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            chunks.forEach { chunk ->
                                Text(
                                    text = chunk,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = ThetaMonospace,
                                    color = colors.onSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
