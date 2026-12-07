package io.github.bytejuno.thetacore.plugin.market

import java.io.ByteArrayOutputStream
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class MarketFixture {
    val key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    var now = 1000L
    fun json(type: String = "data", digest: String = "a".repeat(64), signer: String = "b".repeat(64),
        revoked: Boolean = false, versionRevoked: Boolean = false, reason: String = "Withdrawn source",
        mirrors: String = "\"https://one.test/package\",\"https://two.test/package\"", expires: Long = 2000,
        repositoryUrl: String = "https://source.test/version-repo", commit: String = "c".repeat(40)): String =
        """{"schema":1,"generatedAtEpochMs":500,"expiresAtEpochMs":$expires,"reviewModel":"single_maintainer",
            "entries":[{"id":"test.market","type":"$type","name":"Test","summary":"A plugin","author":"Author",
            "repositoryUrl":"https://source.test/repo","reportUrl":"https://source.test/issues",
            "revoked":$revoked,"revokedReason":"$reason","versions":[{"version":"1.0","versionCode":1,"apiLevel":1,
            "sha256":"$digest",${if (type == "script") "\"signerFingerprint\":null," else if (type != "data") "\"signerFingerprint\":\"$signer\"," else ""}
            "mirrors":[$mirrors],"reviewSummary":"reviewed_source","repositoryUrl":"$repositoryUrl","commit":"$commit",
            "revoked":$versionRevoked,"revokedReason":"$reason"}]}]}"""
    fun sign(bytes: ByteArray): ByteArray = Signature.getInstance("Ed25519").run {
        initSign(key.private); update(bytes); sign()
    }
    fun scriptBundle(id: String = "test.market", versionCode: Long = 1, tool: String = "hello"): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("theta-plugin.json"))
            zip.write("""{"schema":1,"type":"script","id":"$id","name":"Test","version":"$versionCode.0","versionCode":$versionCode,"apiLevel":1,"tools":[{"name":"$tool","entry":"scripts/run.sh"}]}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("scripts/run.sh"))
            zip.write("#!/bin/sh\necho hello\n".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()
    fun verified(json: String = json()) = json.toByteArray().let {
        VerifiedMarketIndex.verify(it, sign(it), listOf(key.public.encoded), now)
    }
    fun bundle(id: String = "test.market", code: Boolean = false, versionCode: Long = 1): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            val manifest = """{"schema":1,"type":"${if (code) "dex" else "data"}","id":"$id","name":"Test","version":"$versionCode.0","versionCode":$versionCode,"apiLevel":1${if (code) ",\"entry\":\"test.Entry\"" else ""}}"""
            zip.putNextEntry(ZipEntry(if (code) "assets/theta-plugin.json" else "theta-plugin.json"))
            zip.write(manifest.toByteArray()); zip.closeEntry()
            if (!code) {
                zip.putNextEntry(ZipEntry("skills/hello/SKILL.md")); zip.write("# Hello".toByteArray()); zip.closeEntry()
            }
        }
    }.toByteArray()
}
