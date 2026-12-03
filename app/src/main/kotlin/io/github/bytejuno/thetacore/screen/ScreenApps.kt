package io.github.bytejuno.thetacore.screen

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*

internal class ScreenApps(private val context: Context) {
    fun list(): ToolResult {
        val apps = context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.ResolveInfoFlags.of(0),
        ).filter { it.activityInfo.enabled && it.activityInfo.applicationInfo.enabled }
            .distinctBy { it.activityInfo.packageName }.sortedBy { it.activityInfo.packageName }
        var bytes = 0
        val items = apps.take(200).mapNotNull { info ->
            val item = buildJsonObject {
                put("name", shortScreenText(info.loadLabel(context.packageManager).toString(), 80))
                put("packageName", info.activityInfo.packageName)
            }
            bytes += item.toString().toByteArray().size
            item.takeIf { bytes <= SCREEN_TREE_BYTES }
        }
        return ToolResult(structured = buildJsonObject {
            put("apps", JsonArray(items)); put("truncated", items.size < apps.size)
        }, effect = ToolEffect.NONE)
    }

    fun search(query: String, includeSystem: Boolean = false, limit: Int = 15): ToolResult {
        val needle = query.trim().lowercase()
        val cappedLimit = limit.coerceIn(1, 50)
        val pm = context.packageManager
        val launchable = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.ResolveInfoFlags.of(0),
        ).filter { it.activityInfo.enabled && it.activityInfo.applicationInfo.enabled }
            .distinctBy { it.activityInfo.packageName }

        data class AppEntry(val name: String, val packageName: String, val isSystem: Boolean)

        val candidates = launchable.map { info ->
            val appInfo = info.activityInfo.applicationInfo
            val system = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            AppEntry(
                name = shortScreenText(info.loadLabel(pm).toString(), 80),
                packageName = info.activityInfo.packageName,
                isSystem = system,
            )
        }.filter { includeSystem || !it.isSystem }

        val ranked = candidates.mapNotNull { entry ->
            val nameLow = entry.name.lowercase()
            val pkgLow = entry.packageName.lowercase()
            val rank = when {
                nameLow == needle || pkgLow == needle -> 0
                nameLow.startsWith(needle) || pkgLow.startsWith(needle) -> 1
                needle in nameLow || needle in pkgLow -> 2
                else -> null
            }
            rank?.let { it to entry }
        }.sortedWith(compareBy<Pair<Int, AppEntry>>({ it.first }, { it.second.name.lowercase() }, { it.second.packageName }))

        val items = ranked.take(cappedLimit).map { (_, entry) ->
            buildJsonObject {
                put("name", entry.name)
                put("packageName", entry.packageName)
            }
        }
        return ToolResult(
            structured = buildJsonObject {
                put("query", query)
                put("apps", JsonArray(items))
                put("totalMatches", ranked.size)
                put("truncated", ranked.size > items.size)
            },
            effect = ToolEffect.NONE,
        )
    }

    fun launch(packageName: String): ToolResult {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return ToolResult(context.getString(R.string.screen_app_missing), isError = true, effect = ToolEffect.NONE)
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ToolResult(context.getString(R.string.screen_action_sent), effect = ToolEffect.APPLIED)
        } catch (_: Exception) {
            ToolResult(context.getString(R.string.screen_action_unknown), isError = true, effect = ToolEffect.UNKNOWN)
        }
    }
}
