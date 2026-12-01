package io.github.bytejuno.thetacore.plugin.market

import io.github.bytejuno.thetacore.plugin.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class MarketLifecycleTest {
    @get:Rule val temp = TemporaryFolder()
    private val f = MarketFixture()
    private fun install(catalog: PluginDataCatalog) = catalog.stage(f.bundle().inputStream()).let {
        catalog.install(it, it.sha256, true)
    }

    @Test fun verifiedDataStageStillRequiresExplicitConfirmationAndRechecksMetadata() {
        val catalog = PluginDataCatalog(temp.root, 1)
        val code = PluginStore(temp.root, temp.root, PluginSignatureVerifier { error("data must not invoke APK verifier") })
        val bytes = f.bundle()
        val (entry, version) = f.verified(f.json(digest = marketDigest(bytes))).selection("test.market", 1, f.now)
        val file = temp.newFile().apply { writeBytes(bytes) }
        val confirmation = MarketConfirmation(entry, version) { }
        val stage = (stageMarketPackage(file, confirmation, code, catalog) as MarketStage.Data).staged
        assertTrue(catalog.restore {}.isEmpty())
        assertThrows(PluginPackageException::class.java) { catalog.install(stage, stage.sha256, false) }
        assertTrue(catalog.restore {}.isEmpty())
        val next = (stageMarketPackage(file, confirmation, code, catalog) as MarketStage.Data).staged
        assertEquals("test.market", catalog.install(next, next.sha256, true).manifest.id)
    }

    @Test fun indexIdentityMismatchDiscardsStageAndDoesNotReservePlugin() {
        val catalog = PluginDataCatalog(temp.root, 1)
        val code = PluginStore(temp.root, temp.root, PluginSignatureVerifier { error("data only") })
        val bytes = f.bundle(id = "other.plugin")
        val (entry, version) = f.verified(f.json(digest = marketDigest(bytes))).selection("test.market", 1, f.now)
        val file = temp.newFile().apply { writeBytes(bytes) }
        assertThrows(PluginPackageException::class.java) {
            stageMarketPackage(file, MarketConfirmation(entry, version) {}, code, catalog)
        }
        assertTrue(temp.root.resolve("plugin-data-staging").listFiles().orEmpty().isEmpty())
        assertTrue(catalog.restore {}.isEmpty())
    }

    @Test fun pluginAndVersionRevocationDisableRealCatalogAndManualEnableSurvivesRefreshAndRestart() = runBlocking {
        val catalog = PluginDataCatalog(temp.root, 1)
        install(catalog)
        val installed = listOf(MarketInstalled("test.market", 1, MarketPluginType.DATA))
        val index = f.verified(f.json(revoked = true))
        MarketRevocations(temp.root).apply(index, installed) { catalog.setEnabled(it.id, false) }
        assertFalse(PluginDataStateStore(temp.root).read("test.market")!!.enabled)
        val notice = MarketRevocations(temp.root).notice("test.market")!!
        assertTrue(notice.applied); assertEquals("Withdrawn source", notice.reason)
        catalog.setEnabled("test.market", true)
        MarketRevocations(temp.root).apply(index, installed) { fail("repeat notice overrode user") }
        assertTrue(PluginDataCatalog(temp.root, 1).restore {}.single().state.enabled)
        // A genuinely different version-specific notice can disable once again.
        MarketRevocations(temp.root).apply(f.verified(f.json(versionRevoked = true, reason = "Version removed")), installed) {
            catalog.setEnabled(it.id, false)
        }
        assertFalse(PluginDataStateStore(temp.root).read("test.market")!!.enabled)
    }

    @Test fun failedDisableRetainsIntentAndRetriesWithoutAcknowledgingSuccess() = runBlocking {
        val index = f.verified(f.json(revoked = true))
        val installed = listOf(MarketInstalled("test.market", 1, MarketPluginType.CODE))
        // A data entry must never disable a code plugin with the same name.
        MarketRevocations(temp.root).apply(index, installed) { fail("cross-type revoke") }
        assertNull(MarketRevocations(temp.root).notice("test.market"))
        val code = f.verified(f.json(type = "code", versionRevoked = true))
        val states = PluginStateStore(temp.root)
        states.write("test.market", PluginState(enabled = true))
        try { MarketRevocations(temp.root).apply(code, installed) { throw IOException("storage full") }; fail("accepted") }
        catch (_: IOException) { }
        assertFalse(MarketRevocations(temp.root).notice("test.market")!!.applied)
        assertTrue(states.read("test.market").enabled)
        MarketRevocations(temp.root).apply(code, installed) { states.write(it.id, states.read(it.id).copy(enabled = false)) }
        assertFalse(states.read("test.market").enabled)
        assertTrue(MarketRevocations(temp.root).notice("test.market")!!.applied)
    }

    @Test fun versionRevocationDoesNotDisableOtherInstalledVersions() = runBlocking {
        MarketRevocations(temp.root).apply(f.verified(f.json(versionRevoked = true)),
            listOf(MarketInstalled("test.market", 2, MarketPluginType.DATA))) { fail("wrong version") }
        assertNull(MarketRevocations(temp.root).notice("test.market"))
    }

    @Test fun runningAndPendingVersionReceiptsSurviveRestartAndNoticeReplacement() = runBlocking {
        val both = listOf(1L, 2L).map { MarketInstalled("test.market", it, MarketPluginType.CODE) }
        val index = f.verified(f.json(type = "code", revoked = true))
        val disabled = mutableListOf<Long>()
        MarketRevocations(temp.root).apply(index, both) { disabled += it.versionCode }
        assertEquals(listOf(1L, 2L), disabled)
        // Manually enabled after both decisions: reversing enumeration must not disable again.
        MarketRevocations(temp.root).apply(index, both.reversed()) { fail("overrode manual enable") }
        assertEquals(2, temp.root.resolve("market-revocations/receipts/test.market").listFiles()!!.size)
        assertTrue(MarketRevocations(temp.root).notice("test.market")!!.applied)
        // New reason is a new decision; each version is still acknowledged independently.
        MarketRevocations(temp.root).apply(f.verified(f.json(type = "code", revoked = true, reason = "New decision")), both) {
            disabled += it.versionCode
        }
        assertEquals(listOf(1L, 2L, 1L, 2L), disabled)
        MarketRevocations(temp.root).apply(index, both) { fail("forgot older acknowledgement") }
    }

    @Test fun legacyLatestAcknowledgementIsPreservedWhenAnotherVersionIsRevoked() = runBlocking {
        val index = f.verified(f.json(type = "code", revoked = true))
        val one = MarketInstalled("test.market", 1, MarketPluginType.CODE)
        MarketRevocations(temp.root).apply(index, listOf(one)) { }
        // Simulate the previous journal format, which stored only the latest notice.
        assertTrue(temp.root.resolve("market-revocations/receipts").deleteRecursively())
        var disabled = 0
        MarketRevocations(temp.root).apply(index, listOf(one.copy(versionCode = 2), one)) { disabled++ }
        assertEquals(1, disabled)
        MarketRevocations(temp.root).apply(index, listOf(one, one.copy(versionCode = 2))) { fail("lost legacy receipt") }
    }
    @Test fun newerIndexCannotOverwriteAnUnfinishedDisable() = runBlocking {
        val journal = MarketRevocations(temp.root)
        val plugin = MarketInstalled("test.market", 1, MarketPluginType.DATA)
        try {
            journal.apply(f.verified(f.json(revoked = true, reason = "First")), listOf(plugin)) {
                throw IOException("disable not committed")
            }
            fail("accepted")
        } catch (_: IOException) { }
        val first = journal.notice(plugin.id)!!
        try {
            journal.apply(f.verified(f.json(revoked = true, reason = "Second")), listOf(plugin)) {
                assertEquals(first, journal.notice(plugin.id))
                throw IOException("still unavailable")
            }
            fail("accepted")
        } catch (_: IOException) { }
        assertEquals(first, journal.notice(plugin.id))
        val reasons = mutableListOf<String?>()
        journal.apply(f.verified(f.json(revoked = true, reason = "Second")), listOf(plugin)) {
            reasons += journal.notice(plugin.id)!!.reason
        }
        assertEquals(listOf("First", "Second"), reasons)
    }

    @Test fun durableReceiptRepairsPendingDisplayWithoutDisablingAgain() = runBlocking {
        val journal = MarketRevocations(temp.root)
        val plugin = MarketInstalled("test.market", 1, MarketPluginType.DATA)
        var pendingBytes = byteArrayOf()
        val notice = temp.root.resolve("market-revocations/test.market.properties")
        try {
            journal.apply(f.verified(f.json(revoked = true)), listOf(plugin)) {
                pendingBytes = notice.readBytes()
                assertTrue(notice.delete()); assertTrue(notice.mkdir())
                notice.resolve("block-replacement").writeText("retained")
            }
            fail("display acknowledgement unexpectedly succeeded")
        } catch (_: IOException) { }
        assertTrue(temp.root.resolve("market-revocations/receipts/test.market").listFiles()!!.isNotEmpty())
        assertTrue(notice.resolve("block-replacement").delete()); assertTrue(notice.delete())
        notice.writeBytes(pendingBytes)
        journal.recover { fail("receipt was ignored") }
        assertTrue(journal.notice(plugin.id)!!.applied)
    }

}
