package io.github.bytejuno.thetacore.settings

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable

internal class SettingsNavigator(initial: SettingsNavigation = SettingsNavigation()) {
    var navigation by mutableStateOf(initial); private set
    fun open(destination: SettingsDestination) { navigation = navigation.open(destination) }
    fun openProject(destination: SettingsDestination, directory: String) {
        require(destination == SettingsDestination.WORKSPACE || destination == SettingsDestination.TERMINAL)
        if (directory.isNotEmpty()) navigation = SettingsNavigation(listOf(destination), directory)
    }
    fun back() { navigation = navigation.back() }
    fun returnToChat() { navigation = SettingsNavigation() }
}

@Composable
internal fun rememberSettingsNavigator(): SettingsNavigator = rememberSaveable(saver = listSaver(
    save = { it.navigation.stack.map(SettingsDestination::name) + listOfNotNull(it.navigation.projectDirectory) },
    restore = { saved ->
        val directory = saved.lastOrNull()?.takeIf { java.io.File(it).isAbsolute }
        val stack = if (directory == null) saved else saved.dropLast(1)
        SettingsNavigator(SettingsNavigation(stack.map(SettingsDestination::valueOf), directory))
    },
)) { SettingsNavigator() }
