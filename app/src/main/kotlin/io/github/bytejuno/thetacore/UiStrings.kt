package io.github.bytejuno.thetacore

import android.app.LocaleManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.bytejuno.thetacore.plugin.PluginLocalePack
import io.github.bytejuno.thetacore.plugin.compatibleTranslation
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsRadioGroup
import io.github.bytejuno.thetacore.settings.SettingsSectionTitle
import java.util.Locale

/** Resource IDs are stable semantic keys; a future language overlay can resolve them here.
 * Never store localized strings in process-owned managers: store UiText and resolve at render time.
 */
internal data class UiText(val key: Int, val arguments: List<Any> = emptyList())
internal fun uiText(key: Int, vararg arguments: Any) = UiText(key, arguments.toList())

internal class UiStrings(
    private val resources: Resources,
    private val pack: PluginLocalePack? = null,
    private val defaults: Resources = resources,
) {
    fun get(key: Int, vararg arguments: Any): String {
        if (pack != null && key in localePackLabels) {
            val text = pack.entries[resources.getResourceEntryName(key)]
            if (text != null && compatibleTranslation(defaults.getString(key), text)) {
                return String.format(pack.locale, text, *arguments)
            }
        }
        return resources.getString(key, *arguments)
    }
    val locale: Locale
        get() = pack?.locale ?: if (!resources.configuration.locales.isEmpty) resources.configuration.locales[0] else Locale.getDefault()
    fun dateTime(timestamp: Long): String = java.text.DateFormat.getDateTimeInstance(
        java.text.DateFormat.DEFAULT, java.text.DateFormat.DEFAULT, resources.configuration.locales[0],
    ).format(java.util.Date(timestamp))
    fun get(text: UiText): String = get(text.key, *text.arguments.map {
        if (it is UiText) get(it) else it
    }.toTypedArray())
}

@Composable
internal fun uiStrings(): UiStrings {
    val context = LocalContext.current
    // Read configuration as Compose state. The immutable snapshot also gives asynchronous
    // formatting a locale-scoped context rather than a retained Application/Activity context.
    val configuration = Configuration(LocalConfiguration.current)
    val pack = LocalLocalePacks.current.selected
    return remember(context, configuration, pack) {
        val resources = context.createConfigurationContext(configuration).resources
        val defaults = if (pack == null) resources else context.createConfigurationContext(
            Configuration(configuration).apply { setLocale(Locale.ENGLISH) },
        ).resources
        UiStrings(resources, pack, defaults)
    }
}

@Composable
internal fun AppLanguageSetting(showTitle: Boolean = true) {
    val context = LocalContext.current
    val choices = LocalLocalePacks.current
    val manager = context.getSystemService(LocaleManager::class.java)
    // LocaleManager is the only persistence owner (minSdk 33). Empty means follow system.
    // No configChanges interception or manual restart: Android recreates the Activity.
    val selected = manager.applicationLocales.let { if (it.isEmpty) "" else hostLanguageTag(it[0]) }
    val builtins = listOf("" to R.string.language_system, "zh" to R.string.language_zh,
        TRADITIONAL_CHINESE to R.string.language_zh_hant, "en" to R.string.language_en)
    // Read the resolved host resource, not the first requested locale (which may be unsupported).
    val activeLanguage = stringResource(R.string.system_settings_language_name)
    Column {
        if (showTitle) SettingsSectionTitle(uiStrings().get(R.string.language_title))
        SettingsCard {
            SettingsRadioGroup {
                builtins.forEachIndexed { index, (tag, label) ->
                    SettingsRadioRow(
                        label = stringResource(label),
                        selected = choices.selected == null && selected == tag,
                        subtitle = if (tag.isEmpty() && choices.selected == null && selected.isEmpty())
                            stringResource(R.string.system_settings_active_language, activeLanguage) else null,
                        onClick = {
                            choices.choose(null)
                            manager.applicationLocales = LocaleList.forLanguageTags(tag)
                        },
                    )
                    if (index < builtins.lastIndex || choices.packs.isNotEmpty()) SettingsCardDivider()
                }
                LocalePackOptions(choices)
            }
        }
    }
}
