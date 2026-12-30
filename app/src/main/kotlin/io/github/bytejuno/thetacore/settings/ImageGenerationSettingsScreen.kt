package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.provider.openai.ImageService
import io.github.bytejuno.thetacore.agent.provider.openai.imageCapabilities
import io.github.bytejuno.thetacore.provider.*
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.uiStrings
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
        val active = imageEntries.firstOrNull { it.third == activeRef }?.let { (connection, model) ->
            imageCapabilities(model.endpointFor(connection), model.protocolFor(connection), model.modelId)
        }
        val aspects = active?.aspects ?: IMAGE_ASPECT_RATIOS
        val resolutions = active?.resolutions ?: IMAGE_RESOLUTIONS
        SettingsSectionTitle(strings.get(R.string.image_settings_model_section))
        SettingsItemGroup(imageEntries.size + 1) { index ->
            if (index == 0) {
                SettingsRadioRow(
                    label = strings.get(R.string.image_settings_model_none),
                    subtitle = strings.get(R.string.image_settings_model_none_hint),
                    selected = activeRef == null,
                    enabled = enabled,
                    onClick = { onSelectModel(null) },
                )
            } else {
                val (connection, model, ref) = imageEntries[index - 1]
                val capabilities = imageCapabilities(model.endpointFor(connection), model.protocolFor(connection), model.modelId)
                val action = when {
                    capabilities.requiresReference && capabilities.maxReferences == 1 -> strings.get(R.string.image_edit_one)
                    capabilities.requiresReference -> strings.get(R.string.image_edit_only, capabilities.maxReferences)
                    capabilities.maxReferences == 0 -> strings.get(R.string.image_generate_only)
                    capabilities.maxReferences == 1 -> strings.get(R.string.image_can_edit_one)
                    else -> strings.get(R.string.image_can_edit, capabilities.maxReferences)
                }
                val tiers = capabilities.resolutions.joinToString(strings.get(R.string.image_tier_separator))
                val sizes = when {
                    tiers.isEmpty() -> strings.get(R.string.image_settings_auto)
                    capabilities.service == ImageService.OPENAI -> strings.get(R.string.image_quality_tiers, tiers)
                    else -> tiers
                }
                SettingsRadioRow(
                    label = model.label,
                    subtitle = strings.get(R.string.image_service_detail, connection.displayName, action, sizes),
                    selected = activeRef == ref,
                    enabled = enabled,
                    onClick = { onSelectModel(ref) },
                )
            }
        }
        if (catalog != null && imageEntries.isEmpty()) {
            SettingsHintText(strings.get(R.string.image_settings_model_empty))
        }
        SettingsCard {
            SettingsLink(
                strings.get(R.string.image_settings_manage_providers),
                strings.get(R.string.image_settings_manage_providers_hint),
                enabled = enabled,
                onClick = manageProviders,
            )
        }
        SettingsSectionTitle(strings.get(R.string.image_settings_aspect))
        val auto = strings.get(R.string.image_settings_auto)
        SettingsCard {
            SettingsChoiceTiles<String?>(
                choices = listOf(null to auto) + aspects.map { it to it },
                selected = prefs.aspectRatio?.takeIf { it in aspects },
                enabled = enabled,
                preview = { value, ink -> RatioPreview(value, ink) },
            ) { onUpdatePrefs(prefs.copy(aspectRatio = it)) }
        }
        SettingsSectionTitle(strings.get(R.string.image_settings_resolution))
        SettingsCard {
            SettingsChoiceTiles<String?>(
                choices = listOf(null to auto) + resolutions.map { it to it },
                selected = prefs.resolution?.takeIf { it in resolutions },
                enabled = enabled,
                minimum = 66.dp,
            ) { onUpdatePrefs(prefs.copy(resolution = it)) }
        }
        SettingsHintText(strings.get(R.string.image_settings_hint))
        SettingsHintText(strings.get(R.string.image_output_bound))
    }
}

@Composable
private fun RatioPreview(value: String?, ink: Color) {
    val shape = thetaShape(Corner.MICRO)
    val w = value?.substringBefore(':')?.toFloatOrNull() ?: 1f
    val h = value?.substringAfter(':')?.toFloatOrNull() ?: 1f
    val unit = 20.dp / maxOf(w, h, 1f)
    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(unit * w, unit * h).border(1.5.dp, ink, shape))
        if (value == null) Box(Modifier.size(9.dp).background(ink, shape))
    }
}
