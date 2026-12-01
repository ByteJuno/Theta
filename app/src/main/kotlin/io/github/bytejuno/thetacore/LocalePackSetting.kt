package io.github.bytejuno.thetacore

import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import io.github.bytejuno.thetacore.plugin.PluginLocalePack
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.providesLocales
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import kotlinx.coroutines.CancellationException

internal data class LocalePackChoices(
    val packs: List<PluginLocalePack> = emptyList(),
    val selected: PluginLocalePack? = null,
    val choose: (PluginLocalePack?) -> Unit = {},
)

internal val LocalLocalePacks = compositionLocalOf { LocalePackChoices() }

@Composable
internal fun ProvideLocalePacks(manager: PluginManager, content: @Composable () -> Unit) {
    val ready = manager.dataThemesReady
    val selections = manager.dataPlugins.filter { it.providesLocales }.map { it.selection }
    var loaded by remember(manager) { mutableStateOf(emptyList<PluginLocalePack>()) }
    LaunchedEffect(manager, ready, selections) {
        if (ready) {
            loaded = try { manager.activeLocalePacks() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptyList() }
        }
    }
    val available = loaded.filter { it.selection in selections }
    val choices = LocalePackChoices(available, available.firstOrNull { it.key == manager.selectedLocalePackKey }, manager::chooseLocalePack)
    CompositionLocalProvider(LocalLocalePacks provides choices, content = content)
}

@Composable
internal fun LocalePackOptions(choices: LocalePackChoices) {
    choices.packs.forEachIndexed { index, pack ->
        SettingsRadioRow(
            label = stringResource(R.string.locale_pack_option, pack.locale.getDisplayName(pack.locale), pack.selection.manifest.id),
            selected = choices.selected?.key == pack.key,
            onClick = { choices.choose(pack) },
        )
        if (index < choices.packs.lastIndex) SettingsCardDivider()
    }
}
