package io.github.bytejuno.thetacore

// Only presentation labels opt in. New disclosures, risk descriptions and consent actions
// must stay host-controlled even when they use the same UiStrings lookup as ordinary text.
internal val localePackLabels = setOf(
    R.string.language_title, R.string.locale_pack_option,
    R.string.chat_title, R.string.chat_sessions, R.string.chat_settings, R.string.session_title,
    R.string.memory_title, R.string.web_title, R.string.automation_title, R.string.mcp_title,
    R.string.plugins_title, R.string.providers_title, R.string.chat_profiles_title,
    R.string.chat_image_title, R.string.checkpoint_title, R.string.background_title,
    R.string.floating_progress_title, R.string.settings_customization, R.string.settings_appearance,
    R.string.settings_models_agent, R.string.identity_title, R.string.identity_personas, R.string.identity_characters,
    R.string.skills_title, R.string.skills_failed, R.string.skills_summary, R.string.settings_system,
)
