package io.github.bytejuno.thetacore.plugin.market

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.hook.HookDescriptor
import io.github.bytejuno.thetacore.hook.HookDiagnosticsPanel
import io.github.bytejuno.thetacore.hook.HookHost
import io.github.bytejuno.thetacore.hook.newHookPayloadName
import io.github.bytejuno.thetacore.plugin.PluginDataCatalog
import io.github.bytejuno.thetacore.plugin.PluginFailureReason
import io.github.bytejuno.thetacore.plugin.PluginImportSession
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.PluginPackageException
import io.github.bytejuno.thetacore.plugin.PluginSignatureVerifier
import io.github.bytejuno.thetacore.plugin.PluginSigners
import io.github.bytejuno.thetacore.plugin.PluginStore
import io.github.bytejuno.thetacore.ui.plugins.MarketDiscoverContent
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class MarketHookTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun hookApkBytes(
        id: String = "test.market",
        version: Long = 1L,
        target: String = "com.heytap.speechassist",
        entry: String = "vendor.WakeupHook",
    ): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("assets/theta-hook.json"))
            zip.write("""{"schema":1,"id":"$id","version":$version,"target":"$target","entry":"$entry"}""".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    private fun hookIndexJson(
        fixture: MarketFixture,
        digest: String,
        signerField: String?,
        revoked: Boolean = false,
        expires: Long = fixture.now + 100_000,
    ): String {
        val signerPart = when (signerField) {
            null -> ""
            else -> "\"signerFingerprint\":\"$signerField\","
        }
        return """{"schema":1,"generatedAtEpochMs":500,"expiresAtEpochMs":$expires,"reviewModel":"dual_review",
            "entries":[{"id":"test.market","type":"hook","name":"Xiaobu Wakeup","summary":"Redirects voice key to Theta","author":"Community",
            "repositoryUrl":"https://source.test/hook-repo","reportUrl":"https://source.test/hook-repo/issues",
            "revoked":$revoked,"revokedReason":"Hook withdrawn","versions":[{"version":"1.0","versionCode":1,"apiLevel":1,
            "sha256":"$digest",$signerPart
            "mirrors":["https://one.test/hook.apk"],"reviewSummary":"reviewed_source","repositoryUrl":"https://source.test/hook-repo",
            "commit":"${"c".repeat(40)}","revoked":false}]}]}"""
    }

    @Test fun marketIndexAndStagingAcceptUnsignedAndSignedHooksAndRejectBadSigner() {
        val root = Files.createTempDirectory("market-hook-stage").toFile()
        try {
            val fixture = MarketFixture()
            val bytes = hookApkBytes(target = "com.android.systemui")
            val digest = marketDigest(bytes)
            val file = File(root, "hook.apk").apply { writeBytes(bytes) }
            val store = PluginStore(root, root, PluginSignatureVerifier { error("code only") })
            val dataCatalog = PluginDataCatalog(root, 1)

            // 1. Unsigned / absent signerFingerprint allowed through.
            val unsignedIndex = fixture.verified(hookIndexJson(fixture, digest, signerField = null))
            val (uEntry, uVersion) = unsignedIndex.selection("test.market", 1, fixture.now)
            assertNull(uVersion.signerFingerprint)
            val uStage = stageMarketPackage(file, MarketConfirmation(uEntry, uVersion) {}, store, dataCatalog)
            assertTrue(uStage is MarketStage.Hook)
            assertEquals("com.android.systemui", (uStage as MarketStage.Hook).staged.hook.descriptor.target)
            assertEquals("", uStage.staged.hook.signers)

            // 2. Blank signerFingerprint also allowed through.
            val blankIndex = fixture.verified(hookIndexJson(fixture, digest, signerField = ""))
            val (bEntry, bVersion) = blankIndex.selection("test.market", 1, fixture.now)
            assertNull(bVersion.signerFingerprint)
            assertTrue(stageMarketPackage(file, MarketConfirmation(bEntry, bVersion) {}, store, dataCatalog) is MarketStage.Hook)

            // 3. Signed hook with matching fingerprint succeeds.
            val expectedSigner = "b".repeat(64)
            val signedIndex = fixture.verified(hookIndexJson(fixture, digest, signerField = expectedSigner))
            val (sEntry, sVersion) = signedIndex.selection("test.market", 1, fixture.now)
            val matchingVerifier = PluginSignatureVerifier { PluginSigners(listOf(expectedSigner)) }
            val sStage = stageMarketPackage(file, MarketConfirmation(sEntry, sVersion) {}, store, dataCatalog, matchingVerifier)
            assertTrue(sStage is MarketStage.Hook)
            assertEquals(expectedSigner, (sStage as MarketStage.Hook).staged.hook.signers)

            // 4. Signed hook with mismatched fingerprint fails with SIGNER_MISMATCH.
            val wrongVerifier = PluginSignatureVerifier { PluginSigners(listOf("d".repeat(64))) }
            val error = assertThrows(PluginPackageException::class.java) {
                stageMarketPackage(file, MarketConfirmation(sEntry, sVersion) {}, store, dataCatalog, wrongVerifier)
            }
            assertEquals(PluginFailureReason.SIGNER_MISMATCH, error.reason)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun revokedMarketHookIsAutomaticallyDisabledAndCanBeManuallyReenabled() {
        val root = Files.createTempDirectory("market-hook-revoke").toFile()
        val base = RuntimeEnvironment.getApplication()
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = root.resolve("files").apply { mkdirs() }
            override fun getCacheDir(): File = root.resolve("cache").apply { mkdirs() }
            override fun getNoBackupFilesDir(): File = root.resolve("preferences").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
        base.getSharedPreferences("theta-hook-registry", Context.MODE_PRIVATE).edit().clear().commit()
        val f = MarketFixture().apply { now = System.currentTimeMillis() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val work = scope.async {
            val manager = PluginManager(context)
            val bytes = hookApkBytes(id = "test.market", version = 1L, target = "com.heytap.speechassist")
            val digest = marketDigest(bytes)
            val descriptor = HookDescriptor.read(bytes)
            HookHost.recordLocalPublishedHookForTest(context, descriptor, newHookPayloadName(), digest, "")
            assertTrue(HookHost.installedHooks(context).single { it.id == "test.market" }.enabled)

            val downloader = MarketDownloader(
                context.cacheDir,
                PluginSignatureVerifier { PluginSigners(listOf("b".repeat(64))) },
                MarketTransfer { _, targetFile, _ -> targetFile.writeBytes(bytes) },
                { f.now },
            )
            val engine = MarketEngine(manager, downloader, listOf(f.key.public.encoded), { f.now })
            // Staging succeeds on unrevoked index.
            val unrevoked = hookIndexJson(f, digest, signerField = null, revoked = false).toByteArray()
            engine.accept(unrevoked, f.sign(unrevoked))
            val session = PluginImportSession()
            val staged = engine.stage("test.market", 1L, session)
            assertTrue(staged is MarketStage.Hook)
            manager.discardImport(session)

            // Revoked index automatically disables the installed Hook via HookHost.
            val revoked = hookIndexJson(f, digest, signerField = null, revoked = true).toByteArray()
            engine.accept(revoked, f.sign(revoked))
            assertFalse(HookHost.installedHooks(context).single { it.id == "test.market" }.enabled)
            val notice = manager.marketNotice("test.market")
            assertEquals(MarketPluginType.HOOK, notice!!.type)
            assertEquals("Hook withdrawn", notice.reason)
            assertTrue(notice.applied)

            // User can manually re-enable and subsequent index refresh does not override user choice.
            manager.reenableMarketHook("test.market")
            assertTrue(HookHost.installedHooks(context).single { it.id == "test.market" }.enabled)
            engine.accept(revoked, f.sign(revoked))
            assertTrue(HookHost.installedHooks(context).single { it.id == "test.market" }.enabled)
        }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!work.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.yield()
            }
            assertTrue("market hook revocation test did not finish", work.isCompleted)
            runBlocking { work.await() }
        } finally {
            scope.cancel()
            base.getSharedPreferences("theta-hook-registry", Context.MODE_PRIVATE).edit().clear().commit()
            root.deleteRecursively()
        }
    }

    @Test fun marketDiscoverOffersInstallForHookPluginsAndDiagnosticsPanelDisablesIndividually() {
        val fixture = MarketFixture()
        val index = fixture.verified(hookIndexJson(fixture, "a".repeat(64), signerField = null, expires = Long.MAX_VALUE)).index
        val source = MarketSource.parse("https://example.org/index.json", Base64.getEncoder().encodeToString(fixture.key.public.encoded))!!
        var stagedSelection: Pair<String, Long>? = null
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            activity.applicationContext.getSharedPreferences("theta-hook-registry", Context.MODE_PRIVATE).edit().clear().commit()
            HookHost.recordLocalPublishedHookForTest(
                activity,
                HookDescriptor("vendor.xiaobu.hook", 1L, "com.heytap.speechassist", "vendor.Entry"),
                newHookPayloadName(),
                "a".repeat(64),
                "",
            )
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    ThetaTheme(systemDark = false) {
                        MaterialTheme {
                            MarketDiscoverContent(
                                source = source,
                                isCustomSource = true,
                                index = index,
                                loading = false,
                                failure = null,
                                inventory = emptyList(),
                                notices = emptyList(),
                                reenable = {},
                                staging = false,
                                blocked = false,
                                error = null,
                                stage = { id, version -> stagedSelection = id to version },
                                cancel = {},
                                configure = {},
                                refresh = {},
                            )
                        }
                    }
                }
            })
            compose.waitForIdle()
            compose.onNodeWithText(activity.getString(R.string.install)).performScrollTo().assertIsEnabled().performClick()
            assertEquals("test.market" to 1L, stagedSelection)

            // Verify HookDiagnosticsPanel displays published hook and disables it individually.
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    ThetaTheme(systemDark = false) {
                        HookDiagnosticsPanel()
                    }
                }
            })
            compose.waitForIdle()
            compose.onNodeWithText(activity.getString(R.string.hook_item_metadata, "vendor.xiaobu.hook", 1L, "com.heytap.speechassist")).assertExists()
            compose.onNodeWithText(activity.getString(R.string.hook_state_enabled)).assertExists()
            compose.onNodeWithText(activity.getString(R.string.hook_disable_one)).performClick()
            compose.waitUntil(timeoutMillis = 5_000) {
                !HookHost.publishedHooks.value.single { it.id == "vendor.xiaobu.hook" }.enabled
            }
        } finally {
            controller.get().applicationContext.getSharedPreferences("theta-hook-registry", Context.MODE_PRIVATE).edit().clear().commit()
            controller.pause().stop().destroy()
        }
    }
}
