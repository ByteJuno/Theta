package io.github.bytejuno.thetacore.settings

/** A shortcut starts at its destination; the hub adds a parent only when actually visited. */
internal enum class SettingsDestination { CHAT, HOME, PROVIDERS, USAGE, PERSONAS, MEMORY, AUTOMATION, MCP, PLUGINS, WEB_SEARCH, DEVICE_PERMISSIONS, HOST_CAPABILITIES, REMOTE_CONTROL, SAFETY, TOOLS, APPEARANCE, LANGUAGE, BACKGROUND, FLOATING_PROGRESS, VOICE, BACKUP, ABOUT, WORKSPACE, TERMINAL, GALLERY, IMAGE_GENERATION, CHARACTERS, SUBAGENTS, CHAT_TITLES, SKILLS, INPUT_PREDICTION }

internal data class SettingsNavigation(
    val stack: List<SettingsDestination> = emptyList(),
    val projectDirectory: String? = null,
) {
    val current: SettingsDestination? get() = stack.lastOrNull()
    fun open(destination: SettingsDestination): SettingsNavigation {
        require(destination != SettingsDestination.CHAT)
        return if (current == destination) this else copy(stack = stack + destination)
    }
    fun back() = if (stack.size <= 1) SettingsNavigation() else copy(stack = stack.dropLast(1))
}
