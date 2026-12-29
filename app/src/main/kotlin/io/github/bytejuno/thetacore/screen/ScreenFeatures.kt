package io.github.bytejuno.thetacore.screen

import android.content.Context
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolRisk
import kotlinx.serialization.json.*

/** Only declarative, re-locatable steps are saved. A raw batch can never be silently recorded. */
internal fun screenSkillPackage(steps: JsonArray): String {
    require(steps.size in 3..MAX_SCREEN_ACTION_STEPS)
    val first = steps.first().jsonObject
    val pkg = when (first["action"]?.jsonPrimitive?.content) {
        "app_launch" -> first["packageName"]
        "screen_wait" -> first["waitForPackage"]
        else -> null
    }?.jsonPrimitive?.content
    require(!pkg.isNullOrBlank() && pkg == pkg.trim()) { "Start a skill by specifying the target package." }
    require(steps.last().jsonObject["action"] == JsonPrimitive("screen_wait"))
    require(!steps.last().jsonObject["waitForText"]?.jsonPrimitive?.content.isNullOrBlank())
    var changed = false
    for ((index, step) in steps.withIndex()) {
        val args = step.jsonObject
        require("index" !in args && "observationId" !in args)
        require(args["waitForPackage"]?.jsonPrimitive?.content?.let { it == pkg } != false)
        when (args.getValue("action").jsonPrimitive.content) {
            "app_launch" -> require(index == 0)
            "screen_tap_text", "screen_scroll" -> changed = true
            "screen_wait" -> require("waitForText" in args || "waitForPackage" in args)
            else -> throw IllegalArgumentException("Skills support only launch, exact labels, scrolling and waits.")
        }
    }
    require(changed)
    return pkg
}

internal class ScreenFeatures(private val context: Context) {
    private val settings = context.getSharedPreferences("screen_features", Context.MODE_PRIVATE)
    private val skills = context.getSharedPreferences("screen_replay", Context.MODE_PRIVATE)
    fun ocrEnabled() = settings.getBoolean("local_ocr", false)
    fun enableOcr(enabled: Boolean) = settings.edit().putBoolean("local_ocr", enabled).apply()
    fun skillsEnabled() = settings.getBoolean("skills", false)
    fun enableSkills(enabled: Boolean) = synchronized(lock) {
        settings.edit().putBoolean("skills", enabled).apply()
        if (!enabled) skills.edit().clear().apply()
    }

    private fun prefix(session: String) = "${session.length}:$session/"
    fun names(session: String): List<String> = if (!skillsEnabled()) emptyList() else
        skills.all.keys.filter { it.startsWith(prefix(session)) }.map { it.removePrefix(prefix(session)) }.sorted()
    fun load(session: String, name: String): JsonArray? {
        if (!skillsEnabled()) return null
        val encoded = skills.getString(prefix(session) + name, null) ?: return null
        return runCatching { Json.parseToJsonElement(encoded).jsonArray }.getOrNull()
    }

    suspend fun forget(env: ToolEnv, name: String): Boolean {
        val key = prefix(env.sessionId) + name
        if (env.unattended || !skillsEnabled() || !skills.contains(key)) return false
        if (!env.requestApproval(context.getString(R.string.screen_skill_forget, name), ToolRisk.DEVICE_CONTROL)) return false
        return synchronized(lock) {
            if (!skillsEnabled() || !skills.contains(key)) return@synchronized false
            skills.edit().remove(key).apply()
            true
        }
    }

    suspend fun approve(env: ToolEnv, name: String, pkg: String, replay: Boolean): Boolean {
        if (env.unattended || !skillsEnabled()) return false
        val prompt = if (replay) context.getString(R.string.screen_skill_play, name, pkg)
            else context.getString(R.string.screen_skill_save, name)
        return env.requestApproval(prompt, ToolRisk.DEVICE_CONTROL) && skillsEnabled()
    }

    fun canSave(session: String, name: String) = skillsEnabled() &&
        !skills.contains(prefix(session) + name) && skills.all.size < 64

    fun save(session: String, name: String, steps: JsonArray): Boolean = synchronized(lock) {
        val key = prefix(session) + name
        if (!canSave(session, name)) return@synchronized false
        skills.edit().putString(key, steps.toString()).apply()
        true
    }
    private companion object { val lock = Any() }
}
