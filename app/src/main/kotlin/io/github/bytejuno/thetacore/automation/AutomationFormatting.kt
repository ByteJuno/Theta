package io.github.bytejuno.thetacore.automation

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun formattedInstant(millis: Long, zone: String): String = Instant.ofEpochMilli(millis).atZone(ZoneId.of(zone))
    .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm VV"))

internal object AutomationUiKeys {
    const val NAME = "automation-name"
    const val PROMPT = "automation-prompt"
    const val SAVE = "automation-save"
}

internal val automationWeekdays = listOf(
    io.github.bytejuno.thetacore.R.string.automation_monday, io.github.bytejuno.thetacore.R.string.automation_tuesday,
    io.github.bytejuno.thetacore.R.string.automation_wednesday, io.github.bytejuno.thetacore.R.string.automation_thursday,
    io.github.bytejuno.thetacore.R.string.automation_friday, io.github.bytejuno.thetacore.R.string.automation_saturday,
    io.github.bytejuno.thetacore.R.string.automation_sunday)

internal data class AutomationChoices(val catalog: io.github.bytejuno.thetacore.provider.ProviderCatalog,
    val personas: List<Pair<String?, String>>)

internal suspend fun loadAutomationChoices(host: io.github.bytejuno.thetacore.ThetaApplication): AutomationChoices {
    val catalog = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { host.providerSettings.readProviderCatalog() }
    return AutomationChoices(catalog, host.plugins.activePromptData().personas.map { it.id to it.name })
}
