package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.plugin.PluginPackageException
import org.junit.Assert.*
import org.junit.Test

class MarketIndexTest {
    @Test fun acceptsExactScriptIndexBytesValidatedByProducerSchema() {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/market/script-index.json")).use { it.readBytes() }
        val f = MarketFixture()
        val index = VerifiedMarketIndex.verify(bytes, f.sign(bytes), listOf(f.key.public.encoded), f.now)
        assertEquals(MarketPluginType.SCRIPT, index.selection("test.market", 1, f.now).first.type)
        assertNull(index.selection("test.market", 1, f.now).second.signerFingerprint)
    }

    @Test fun scriptIndexesVerifyExactBytesAndRejectEveryNonNullSigner() {
        val f = MarketFixture()
        val raw = f.json(type = "script")
        val entry = f.verified(raw).index.entries.single()
        assertEquals(MarketPluginType.SCRIPT, entry.type)
        assertNull(entry.versions.single().signerFingerprint)
        f.verified(raw.replace("\"signerFingerprint\":null,", ""))
        for (signer in listOf("\"${"a".repeat(64)}\"", "\"\"", "\" \"", "false", "123")) {
            assertThrows(PluginPackageException::class.java) {
                f.verified(raw.replace("\"signerFingerprint\":null", "\"signerFingerprint\":$signer"))
            }
        }
        val bytes = raw.toByteArray()
        assertThrows(PluginPackageException::class.java) {
            VerifiedMarketIndex.verify(bytes + 32.toByte(), f.sign(bytes), listOf(f.key.public.encoded), f.now)
        }
    }

    @Test fun sourceAndVerifierRequireACanonicalEd25519PublicKey() {
        val f = MarketFixture()
        val key = f.key.public.encoded
        val message = f.json().toByteArray()
        val signature = f.sign(message)
        val wrongAlgorithm = key.copyOf().apply { this[8] = 0x6e } // id-X25519
        val identityPoint = key.copyOf().apply { fill(0, 12); this[12] = 1 }
        for (invalid in listOf(wrongAlgorithm, identityPoint, key + 0.toByte(), key.copyOf(43))) {
            val base64 = java.util.Base64.getEncoder().encodeToString(invalid)
            assertNull(MarketSource.parse(OFFICIAL_MARKET_INDEX_URL, base64))
            assertFalse(verifiesMarketSignature(invalid, message, signature))
        }
    }

    @Test fun verifiesExactBytesWithPinnedKeyAndAcceptsExpiryBoundary() {
        val f = MarketFixture()
        val bytes = f.json().toByteArray()
        val valid = VerifiedMarketIndex.verify(bytes, f.sign(bytes), listOf(f.key.public.encoded), 2000)
        assertEquals("test.market", valid.selection("test.market", 1, 2000).first.id)
        assertEquals(MarketReviewModel.SINGLE_MAINTAINER, valid.index.reviewModel)
        assertThrows(PluginPackageException::class.java) { valid.selection("test.market", 1, 2001) }
        assertThrows(PluginPackageException::class.java) { valid.selection("test.market", 1, 499) }
        assertThrows(UnsupportedOperationException::class.java) { (valid.index.entries as MutableList).clear() }
    }

    @Test fun tamperingWrongKeyUnsignedAndFutureIndexesFailClosed() {
        val f = MarketFixture(); val bytes = f.json().toByteArray(); val signature = f.sign(bytes)
        for ((raw, sig, keys, time) in listOf(
            Quad(bytes + " ".toByteArray(), signature, listOf(f.key.public.encoded), 1000L),
            Quad(bytes, signature, listOf(MarketFixture().key.public.encoded), 1000L),
            Quad(bytes, byteArrayOf(), listOf(f.key.public.encoded), 1000L),
            Quad(bytes, signature, emptyList(), 1000L),
            Quad(bytes, signature, listOf(f.key.public.encoded), 499L),
            Quad(bytes, signature, listOf(f.key.public.encoded), 2001L),
        )) assertThrows(PluginPackageException::class.java) { VerifiedMarketIndex.verify(raw, sig, keys, time) }
    }
    private data class Quad(val raw: ByteArray, val sig: ByteArray, val keys: List<ByteArray>, val time: Long)

    @Test fun strictSchemaRejectsUnknownDuplicateAndInvalidValuesAtEveryLevel() {
        val f = MarketFixture(); val text = f.json()
        val invalid = listOf(
            text.replace("\"schema\":1", "\"schema\":1,\"extra\":0"),
            text.replace("\"schema\":1", "\"schema\":1,\"sch\\u0065ma\":1"),
            text.replace("\"name\":\"Test\"", "\"name\":\"Test\",\"unknown\":0"),
            text.replace("\"apiLevel\":1", "\"apiLevel\":1,\"unknown\":0"),
            text.replace("\"apiLevel\":1", "\"apiLevel\":1,\"apiLevel\":1"),
            text.replace("\"schema\":1", "\"schema\":1.0"),
            text.replace("\"schema\":1", "\"schema\":2"),
            text.replace("\"versionCode\":1", "\"versionCode\":9223372036854775808"),
            text.replace("\"apiLevel\":1", "\"apiLevel\":2147483648"),
            text.replace("test.market", "../../escape"),
            text.replace("\"revoked\":false", "\"revoked\":\"false\""),
            text.replace("reviewed_source", "safe"),
            text.replace("single_maintainer", "other"),
            text.replace("https://one.test/package", "http://one.test/package"),
            text.replace("https://one.test/package", "https://user:pass@one.test/package"),
            text.replace("https://one.test/package", "https://one.test/package#fragment"),
            f.json(digest = "not-a-hash"), f.json(expires = 100),
            f.json(type = "code").replace("\"signerFingerprint\":\"${"b".repeat(64)}\",", ""),
            f.json(type = "other"), text + "garbage",
            " ".repeat(MARKET_INDEX_MAX_BYTES) + text,
        )
        invalid.forEachIndexed { i, json ->
            try { parseMarketIndex(json.toByteArray()); fail("accepted invalid fixture $i") }
            catch (_: PluginPackageException) { }
        }
        assertThrows(PluginPackageException::class.java) { parseMarketIndex(byteArrayOf(0xc3.toByte(), 0x28)) }
    }

    @Test fun pluginAndVersionRevocationsBlockEveryNewSelection() {
        val f = MarketFixture()
        for (json in listOf(f.json(revoked = true), f.json(versionRevoked = true))) {
            val index = f.verified(json)
            assertThrows(PluginPackageException::class.java) { index.selection("test.market", 1, f.now) }
        }
        assertEquals(MarketPluginType.HOOK, f.verified(f.json(type = "hook")).index.entries.single().type)
    }

    @Test fun signedPluginAndVersionRevocationsRequireAnExplanation() {
        val f = MarketFixture()
        fun withoutReasons(json: String) = json.replace(",\"revokedReason\":\"Withdrawn source\"", "")
        // Unrevoked entries do not need a reason; both revocation scopes do.
        f.verified(withoutReasons(f.json())).selection("test.market", 1, f.now)
        for (wholePlugin in listOf(true, false)) {
            val json = f.json(revoked = wholePlugin, versionRevoked = !wholePlugin)
            val invalid = listOf(withoutReasons(json), json.replace("Withdrawn source", ""),
                json.replace("Withdrawn source", "   "), json.replace("\"Withdrawn source\"", "null"))
            for (raw in invalid) {
                assertThrows(PluginPackageException::class.java) { f.verified(raw) }
            }
            val entry = f.verified(json).index.entries.single()
            val decision = if (wholePlugin) entry.revocation else entry.versions.single().revocation
            assertTrue(decision.revoked)
            assertEquals("Withdrawn source", decision.reason)
        }
    }

    @Test fun everyVersionRequiresAnHttpsRepositoryAndFullSourceCommit() {
        val f = MarketFixture()
        for (commit in listOf("a".repeat(40), "b".repeat(64))) {
            val version = f.verified(f.json(commit = commit)).index.entries.single().versions.single()
            assertEquals(commit, version.commit)
            assertEquals("https://source.test/version-repo", version.repositoryUrl)
        }
        val valid = f.json()
        val invalid = listOf(
            valid.replace("\"commit\":\"${"c".repeat(40)}\",", ""),
            valid.replace("\"repositoryUrl\":\"https://source.test/version-repo\",", ""),
            valid.replace("\"commit\":\"${"c".repeat(40)}\"", "\"commit\":null"),
            valid.replace("\"commit\":\"${"c".repeat(40)}\"", "\"commit\":12"),
            valid.replace("\"commit\":", "\"commit\":\"${"d".repeat(40)}\",\"commit\":"),
        ) + listOf("", "main", "abcdef0", "g".repeat(40), "A".repeat(40), "a".repeat(41)).map { f.json(commit = it) } +
            listOf("http://source.test/repo", "https://user:pass@source.test/repo", "https://source.test/repo#main")
                .map { f.json(repositoryUrl = it) }
        invalid.forEach { raw ->
            assertThrows(PluginPackageException::class.java) { f.verified(raw) }
        }
    }
}
