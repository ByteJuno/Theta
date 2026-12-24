package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.disabledContentColor
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ImageGenerationSettingsScreen(
    host: ThetaApplication,
    back: () -> Unit,
    manageProviders: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { ImageGenerationPreferenceStore(context) }
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf<ProviderCatalog?>(null) }
    var prefs by remember(store) { mutableStateOf(store.read()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }

    LaunchedEffect(host) {
        host.providerSettings.revision.collectLatest {
            try {
                catalog = withContext(Dispatchers.IO) { host.providerSettings.readProviderCatalog() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = true }
        }
    }

    ImageGenerationSettingsContent(
        catalog = catalog,
        prefs = prefs,
        busy = busy,
        error = error,
        back = back,
        manageProviders = manageProviders,
        onSelectModel = { ref ->
            if (busy) return@ImageGenerationSettingsContent
            busy = true; error = false
            scope.launch {
                try {
                    catalog = withContext(Dispatchers.IO) { host.providerSettings.selectImageModel(ref) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = true }
                finally { busy = false }
            }
        },
        onUpdatePrefs = { next ->
            try {
                store.write(next)
                prefs = next
                error = false
            } catch (_: Exception) {
                error = true
            }
        },
    )
}

@Composable
internal fun ImageGenerationSettingsContent(
    catalog: ProviderCatalog?,
    prefs: ImageGenerationPreferences,
    busy: Boolean,
    error: Boolean,
    back: () -> Unit,
    manageProviders: () -> Unit,
    onSelectModel: (ModelRef?) -> Unit,
    onUpdatePrefs: (ImageGenerationPreferences) -> Unit,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val enabled = !busy
    val defaults = ImageGenerationPreferences()
    SettingsPage(
        strings.get(R.string.image_settings_title),
        back,
        canGoBack = !busy,
        headerAction = {
            SettingsHeaderTextAction(
                label = strings.get(R.string.image_settings_reset),
                enabled = enabled && prefs != defaults,
            ) { onUpdatePrefs(defaults) }
        },
    ) {
        if (catalog == null || busy) ThetaLinearProgress(Modifier.fillMaxWidth())
        if (error) {
            SettingsCard {
                Text(
                    strings.get(R.string.image_settings_error),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        val activeRef = catalog?.bindings?.activeImageModelRef
        val imageEntries = catalog?.providers
            ?.filter { it.connection.enabled }
            ?.flatMap { provider ->
                provider.models.filter { it.image }.map { model -> Triple(provider.connection, model, ModelRef(provider.connection.providerId, model.modelId)) }
            }.orEmpty()
        SettingsSectionTitle(strings.get(R.string.image_settings_model_section))
        SettingsCard {
            SettingsRadioRow(
                label = strings.get(R.string.image_settings_model_none),
                subtitle = strings.get(R.string.image_settings_model_none_hint),
                selected = activeRef == null,
                enabled = enabled,
                onClick = { onSelectModel(null) },
            )
            imageEntries.forEach { (connection, model, ref) ->
                SettingsCardDivider()
                SettingsRadioRow(
                    label = model.label,
                    subtitle = connection.displayName,
                    selected = activeRef == ref,
                    enabled = enabled,
                    onClick = { onSelectModel(ref) },
                )
            }
            if (catalog != null && imageEntries.isEmpty()) {
                SettingsCardDivider()
                Text(
                    strings.get(R.string.image_settings_model_empty),
                    Modifier.fillMaxWidth().padding(tokens.pageInset),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SettingsCardDivider()
            SettingsLink(
                strings.get(R.string.image_settings_manage_providers),
                strings.get(R.string.image_settings_manage_providers_hint),
                enabled = enabled,
                onClick = manageProviders,
            )
        }
        SettingsSectionTitle(strings.get(R.string.image_settings_aspect))
        SettingsCard {
            if (tokens.hyper) {
                ImageChoiceGrid(
                    choices = listOf(null to strings.get(R.string.image_settings_auto)) + IMAGE_ASPECT_RATIOS.map { it to it },
                    selected = prefs.aspectRatio,
                    enabled = enabled,
                    onSelect = { onUpdatePrefs(prefs.copy(aspectRatio = it)) },
                )
            } else {
                SettingsRadioRow(
                    label = strings.get(R.string.image_settings_auto),
                    selected = prefs.aspectRatio == null,
                    enabled = enabled,
                    onClick = { onUpdatePrefs(prefs.copy(aspectRatio = null)) },
                )
                IMAGE_ASPECT_RATIOS.forEach { ratio ->
                    SettingsCardDivider()
                    SettingsRadioRow(
                        label = ratio,
                        selected = prefs.aspectRatio == ratio,
                        enabled = enabled,
                        onClick = { onUpdatePrefs(prefs.copy(aspectRatio = ratio)) },
                    )
                }
            }
        }
        SettingsSectionTitle(strings.get(R.string.image_settings_resolution))
        SettingsCard {
            if (tokens.hyper) {
                ImageChoiceGrid(
                    choices = listOf(null to strings.get(R.string.image_settings_auto)) + IMAGE_RESOLUTIONS.map { it to it },
                    selected = prefs.resolution,
                    enabled = enabled,
                    onSelect = { onUpdatePrefs(prefs.copy(resolution = it)) },
                )
            } else {
                SettingsRadioRow(
                    label = strings.get(R.string.image_settings_auto),
                    selected = prefs.resolution == null,
                    enabled = enabled,
                    onClick = { onUpdatePrefs(prefs.copy(resolution = null)) },
                )
                IMAGE_RESOLUTIONS.forEach { resolution ->
                    SettingsCardDivider()
                    SettingsRadioRow(
                        label = resolution,
                        selected = prefs.resolution == resolution,
                        enabled = enabled,
                        onClick = { onUpdatePrefs(prefs.copy(resolution = resolution)) },
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        SettingsHintText(strings.get(R.string.image_settings_hint))
    }
}

@Composable
private fun ImageChoiceGrid(
    choices: List<Pair<String?, String>>,
    selected: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    Column(
        Modifier.fillMaxWidth().padding(14.dp).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choices.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (value, label) ->
                    val active = value == selected
                    val bg = if (active) colors.primaryContainer else Color.Transparent
                    val rim = when {
                        active && enabled -> colors.primary
                        active -> colors.primary.copy(alpha = 0.45f)
                        enabled -> colors.outlineVariant.copy(alpha = if (isDark) 0.42f else 0.52f)
                        else -> colors.outlineVariant.copy(alpha = 0.22f)
                    }
                    val fg = when {
                        !enabled -> colors.disabledContentColor
                        active -> colors.onPrimaryContainer
                        else -> colors.onSurface
                    }
                    val tileCorner = thetaCorner(Corner.TILE)
                    WithSafeSquircle {
                        Box(
                            Modifier.weight(1f).heightIn(min = 44.dp)
                                .squircleSurface(color = bg, cornerRadius = tileCorner)
                                .squircleBorder(if (active) 1.5.dp else 1.dp, rim, cornerRadius = tileCorner)
                                .selectable(active, enabled = enabled, role = Role.RadioButton) { onSelect(value) }
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = fg,
                                maxLines = 1,
                            )
                        }
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
