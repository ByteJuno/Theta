package io.github.bytejuno.thetacore.backup

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import io.github.bytejuno.thetacore.mcp.McpConnectionStore
import io.github.bytejuno.thetacore.storage.androidSecretCipher
import kotlinx.serialization.json.*
import java.io.File
import java.net.URI

internal fun portableSettingsTargets(context: Context, cipher: io.github.bytejuno.thetacore.storage.SecretCipher? = null): List<BackupTarget> {
    val root = context.noBackupFilesDir.canonicalFile
    val mcpCipher = cipher ?: androidSecretCipher("theta.mcp.credentials.v1", "theta-mcp-credentials-v1", allowKeyRecovery = false)
    return listOf(
        BackupTarget("config/language.json", BackupSection.CONFIG, File(context.filesDir.canonicalFile, "backup-language.json"),
            generated = true,
            snapshot = { output -> output.writeText(buildJsonObject {
                put("tags", context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
            }.toString()) }, validate = { languageTags(it); Unit }),
        BackupTarget("config/mcp.json", BackupSection.CONFIG, File(root, "mcp-connections.bin"), generated = true,
            snapshot = { output ->
                val connections = McpConnectionStore(root, mcpCipher).read()
                output.writeText(JsonArray(connections.map { connection -> buildJsonObject {
                    val endpoint = URI(connection.url)
                    require(endpoint.userInfo == null && endpoint.rawQuery == null && endpoint.rawFragment == null)
                    put("id", connection.id); put("name", connection.name); put("url", connection.url)
                } }).toString())
            }, validate = { portableMcp(it); Unit }, prepareRestore = { file ->
                // Restore disabled connections without any authorization fields. Encryption is local
                // to the destination device; neither ciphertext nor a Keystore alias enters the ZIP.
                val records = portableMcp(file)
                val plain = JsonArray(records.map { obj -> buildJsonObject {
                    put("id", obj.getValue("id")); put("name", obj.getValue("name")); put("url", obj.getValue("url"))
                    put("enabled", false); put("token", ""); put("header", "Authorization")
                    put("revision", java.util.UUID.randomUUID().toString())
                } }).toString().toByteArray(Charsets.UTF_8)
                try { file.writeBytes(mcpCipher.encrypt(plain)) } finally { plain.fill(0) }
            }),
    )
}

private fun portableMcp(file: File): List<JsonObject> {
    require(file.length() <= 1024 * 1024)
    val records = Json.parseToJsonElement(file.readText()).jsonArray.map { it.jsonObject }
    require(records.size <= 128)
    require(records.map { it.getValue("id").jsonPrimitive.content }.distinct().size == records.size)
    records.forEach { obj ->
        require(obj.keys == setOf("id", "name", "url"))
        val url = obj.getValue("url").jsonPrimitive.content
        val endpoint = URI(url)
        require(endpoint.userInfo == null && endpoint.rawQuery == null && endpoint.rawFragment == null)
        io.github.bytejuno.thetacore.mcp.McpConnection(obj.getValue("id").jsonPrimitive.content,
            obj.getValue("name").jsonPrimitive.content, url, false)
    }
    return records
}

private fun languageTags(file: File): String {
    require(file.length() <= 1024)
    val obj = Json.parseToJsonElement(file.readText()).jsonObject
    require(obj.keys == setOf("tags"))
    return obj.getValue("tags").jsonPrimitive.content.also { tags ->
        require(tags.length <= 128 && tags.matches(Regex("[a-zA-Z0-9,-]*")))
        require(LocaleList.forLanguageTags(tags).toLanguageTags() == tags)
    }
}

internal fun applyRestoredLanguage(context: Context) {
    val file = File(context.filesDir.canonicalFile, "backup-language.json")
    if (file.isFile) {
        context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(languageTags(file))
        file.delete()
    }
}
