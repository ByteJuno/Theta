package io.github.bytejuno.thetacore.remote

import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal const val DEFAULT_REMOTE_CONTROL_PORT = 18790

internal data class RemoteControlConfig(
    val httpEnabled: Boolean = false,
    val bindLan: Boolean = false,
    val port: Int = DEFAULT_REMOTE_CONTROL_PORT,
    val bearerToken: String = "",
    val intentEnabled: Boolean = true,
    val intentPassphrase: String = "",
) {
    val bindHost: String get() = if (bindLan) "0.0.0.0" else "127.0.0.1"
    val hasBearerToken: Boolean get() = bearerToken.trim().isNotEmpty()
    val hasIntentPassphrase: Boolean get() = intentPassphrase.trim().isNotEmpty()

    fun mcpEndpointUrl(lanIp: String? = null): String {
        val host = if (bindLan && !lanIp.isNullOrBlank()) lanIp else "127.0.0.1"
        return "http://$host:$port/mcp"
    }
}

internal interface RemoteControlConfigStore {
    fun read(): RemoteControlConfig
    fun write(config: RemoteControlConfig)
}

internal class FileRemoteControlConfigStore(private val file: File) : RemoteControlConfigStore {
    override fun read(): RemoteControlConfig {
        if (!file.isFile) return RemoteControlConfig()
        return runCatching {
            val obj = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
            RemoteControlConfig(
                httpEnabled = obj["httpEnabled"]?.jsonPrimitive?.booleanOrNull ?: false,
                bindLan = obj["bindLan"]?.jsonPrimitive?.booleanOrNull ?: false,
                port = (obj["port"]?.jsonPrimitive?.intOrNull ?: DEFAULT_REMOTE_CONTROL_PORT).coerceIn(1024, 65535),
                bearerToken = obj["bearerToken"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                intentEnabled = obj["intentEnabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                intentPassphrase = obj["intentPassphrase"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            )
        }.getOrDefault(RemoteControlConfig())
    }

    override fun write(config: RemoteControlConfig) {
        file.parentFile?.mkdirs()
        val payload = buildJsonObject {
            put("httpEnabled", config.httpEnabled)
            put("bindLan", config.bindLan)
            put("port", config.port.coerceIn(1024, 65535))
            put("bearerToken", config.bearerToken.trim())
            put("intentEnabled", config.intentEnabled)
            put("intentPassphrase", config.intentPassphrase.trim())
        }.toString()
        file.writeText(payload, Charsets.UTF_8)
    }
}

internal fun detectLocalLanIpv4(): String? = runCatching {
    val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
    val candidates = mutableListOf<String>()
    while (interfaces.hasMoreElements()) {
        val iface = interfaces.nextElement()
        if (!iface.isUp || iface.isLoopback) continue
        val addrs = iface.inetAddresses
        while (addrs.hasMoreElements()) {
            val addr = addrs.nextElement()
            if (addr is Inet4Address && !addr.isLoopbackAddress) {
                addr.hostAddress?.takeIf { it.isNotBlank() }?.let { candidates += it }
            }
        }
    }
    candidates.firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("100.") }
        ?: candidates.firstOrNull()
}.getOrNull()
