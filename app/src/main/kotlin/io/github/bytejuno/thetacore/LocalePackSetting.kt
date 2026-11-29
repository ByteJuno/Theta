package io.github.bytejuno.thetacore

import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.bytejuno.thetacore.plugin.PluginLocalePack
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.providesLocales
import kotlinx.coroutines.CancellationException

internal data class LocalePackChoices(
    val packs: List<PluginLocalePack> = emptyList(),
    val selected: PluginLocalePack? = null,
    val choose: (String?) -> Unit = {},
)

internal val LocalLocalePacks = compositionLocalOf { LocalePackChoices() }

@Composable
internal fun ProvideLocalePacks(manager: PluginManager, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { LocalePackPreference(context) }
    var key by remember(preferences) { mutableStateOf(preferences.selected) }
    val choose: (String?) -> Unit = { next ->
        preferences.selected = next
        key = next
    }
    val ready = manager.dataThemesReady
    val selections = manager.dataPlugins.filter { it.providesLocales }.map { it.selection }
    var loaded by remember(manager) { mutableStateOf(emptyList<PluginLocalePack>()) }
    LaunchedEffect(manager, ready, selections) {
        if (ready) {
            loaded = try { manager.activeLocalePacks() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptyList() }
            if (key != null && loaded.none { it.key == key }) choose(null)
        }
    }
    val available = loaded.filter { it.selection in selections }
    val choices = LocalePackChoices(available, available.firstOrNull { it.key == key }, choose)
    CompositionLocalProvider(LocalLocalePacks provides choices, content = content)
}

@Composable
internal fun LocalePackOptions(choices: LocalePackChoices) {
    for (pack in choices.packs) {
        TextButton(onClick = { choices.choose(pack.key) }) {
            RadioButton(selected = choices.selected?.key == pack.key, onClick = null)
            Text(stringResource(R.string.locale_pack_option, pack.locale.getDisplayName(pack.locale), pack.selection.manifest.id))
        }
    }
}
