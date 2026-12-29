package io.github.bytejuno.thetacore.plugin

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.plugins.CodePluginInstallDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h640dp-mdpi")
class OpenPluginPolicyTest {
    @get:Rule val compose = createEmptyComposeRule()

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun codeApk(id: String = "test.open.plugin", version: Long = 1L, extraEntries: Map<String, ByteArray> = emptyMap()): ByteArray {
        val entries = linkedMapOf(
            "assets/theta-plugin.json" to """{"schema":1,"type":"dex","id":"$id","name":"OpenPlugin","version":"$version.0","versionCode":$version,"apiLevel":1,"entry":"test.Entry"}""".toByteArray(),
        )
        entries.putAll(extraEntries)
        return buildZip(entries)
    }

    private fun dataZip(id: String = "test.open.data", version: Long = 1L): ByteArray = buildZip(
        mapOf(
            "theta-plugin.json" to """{"schema":1,"type":"data","id":"$id","name":"OpenData","version":"$version.0","versionCode":$version,"apiLevel":1}""".toByteArray(),
            "skills/demo/SKILL.md" to "# Demo skill\n".toByteArray(),
        ),
    )

    /** Injects a synthetic APK Signing Block immediately before the ZIP Central Directory and adjusts EOCD offset. */
    private fun withApkSigningBlock(zipBytes: ByteArray): ByteArray {
        var eocd = zipBytes.size - 22
        while (eocd >= 0) {
            val sig = ByteBuffer.wrap(zipBytes, eocd, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (sig == 0x06054b50) break
            eocd--
        }
        check(eocd >= 0)
        val centralOffset = ByteBuffer.wrap(zipBytes, eocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val block = ByteArrayOutputStream().apply {
            val size = 24L // 8-byte payload + 8-byte size + 16-byte magic = 32 total, block size excludes first 8 bytes
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(size).array())
            write(ByteArray(8))
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(size).array())
            write("APK Sig Block 42".toByteArray(Charsets.US_ASCII))
        }.toByteArray()
        val result = ByteArray(zipBytes.size + block.size)
        System.arraycopy(zipBytes, 0, result, 0, centralOffset)
        System.arraycopy(block, 0, result, centralOffset, block.size)
        System.arraycopy(zipBytes, centralOffset, result, centralOffset + block.size, zipBytes.size - centralOffset)
        val newCentralOffset = centralOffset + block.size
        val newEocd = eocd + block.size
        ByteBuffer.wrap(result, newEocd + 16, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(newCentralOffset)
        return result
    }

    @Test fun signatureMetadataDetectionDistinguishesUnsignedFromSignedAndTamperedApks() {
        val dir = Files.createTempDirectory("theta-sig-detect").toFile()
        try {
            val unsigned = File(dir, "unsigned.apk").apply { writeBytes(codeApk()) }
            assertFalse(hasApkSignatureMetadata(unsigned))

            // Unsigned JAR with only META-INF/MANIFEST.MF (no .SF/.RSA/.DSA/.EC/SIG-*) is still unsigned.
            val manifestOnly = File(dir, "manifest-only.apk").apply {
                writeBytes(codeApk(extraEntries = mapOf("META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\r\n".toByteArray())))
            }
            assertFalse(hasApkSignatureMetadata(manifestOnly))

            // V1 JAR signature entry present.
            val v1 = File(dir, "v1.apk").apply {
                writeBytes(codeApk(extraEntries = mapOf("META-INF/CERT.RSA" to byteArrayOf(1, 2, 3))))
            }
            assertTrue(hasApkSignatureMetadata(v1))

            // V2/V3 APK Signing Block present before central directory.
            val v2 = File(dir, "v2.apk").apply { writeBytes(withApkSigningBlock(codeApk())) }
            assertTrue(hasApkSignatureMetadata(v2))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun platformVerifierAllowsUnsignedExtractsSignedAndRejectsTamperedSignedApks() {
        val dir = Files.createTempDirectory("theta-platform-verifier").toFile()
        try {
            val unsignedApk = File(dir, "unsigned.apk").apply { writeBytes(codeApk()) }
            val signedApk = File(dir, "signed.apk").apply { writeBytes(withApkSigningBlock(codeApk())) }
            val tamperedApk = File(dir, "tampered.apk").apply { writeBytes(withApkSigningBlock(codeApk())) }
            val corruptApk = File(dir, "corrupt.apk").apply { writeBytes(codeApk()) }

            val certBytes = okhttp3.tls.HeldCertificate.Builder().build().certificate.encoded
            val expectedSha = MessageDigest.getInstance("SHA-256").digest(certBytes).joinToString("") { "%02x".format(it) }

            val pm = RuntimeEnvironment.getApplication().packageManager
            val signedSigningInfo = SigningInfo().also {
                shadowOf(it).setSignatures(arrayOf(Signature(certBytes)))
            }
            val signedInfo = PackageInfo().apply {
                packageName = "test.signed"
                applicationInfo = ApplicationInfo().apply { targetSdkVersion = 34 }
                signingInfo = signedSigningInfo
            }
            val unsignedInfo = PackageInfo().apply {
                packageName = "test.unsigned"
                applicationInfo = ApplicationInfo().apply { targetSdkVersion = 34 }
            }
            val customPm = object : PackageManagerWrapper(pm) {
                @Suppress("DEPRECATION")
                override fun getPackageArchiveInfo(archiveFilePath: String, flags: PackageInfoFlags): PackageInfo? {
                    val rawFlags = flags.value
                    val wantsSigs = (rawFlags and (GET_SIGNATURES.toLong() or GET_SIGNING_CERTIFICATES.toLong())) != 0L
                    return when (archiveFilePath) {
                        signedApk.absolutePath -> signedInfo
                        unsignedApk.absolutePath -> if (wantsSigs) null else unsignedInfo
                        tamperedApk.absolutePath -> if (wantsSigs) null else unsignedInfo
                        corruptApk.absolutePath -> null
                        else -> super.getPackageArchiveInfo(archiveFilePath, flags)
                    }
                }
            }
            val openVerifier = PlatformPluginSignatureVerifier(customPm)

            // 1. Valid signed APK returns extracted SHA-256 fingerprint.
            val verifiedSigned = openVerifier.verify(signedApk)
            assertEquals(listOf(expectedSha), verifiedSigned.sha256)
            assertTrue(verifiedSigned.isSigned)

            // 2. Unsigned APK: signed query returns null (no certificates), flags=0 returns valid PackageInfo.
            val verifiedUnsigned = openVerifier.verify(unsignedApk)
            assertTrue(verifiedUnsigned.isUnsigned)
            assertEquals(emptyList<String>(), verifiedUnsigned.sha256)

            // 3. Tampered signed APK (has APK Signing Block, signed query failed) -> SIGNATURE_INVALID!
            val tamperedError = assertThrows(PluginPackageException::class.java) {
                openVerifier.verify(tamperedApk)
            }
            assertEquals(PluginFailureReason.SIGNATURE_INVALID, tamperedError.reason)

            // 4. Corrupt / unparseable unsigned archive -> SIGNATURE_INVALID!
            val corruptError = assertThrows(PluginPackageException::class.java) {
                openVerifier.verify(corruptApk)
            }
            assertEquals(PluginFailureReason.SIGNATURE_INVALID, corruptError.reason)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun directInstallSupportsUnsignedCrossSignerUpgradeDataPreservationAndRejectsTampered() {
        val root = Files.createTempDirectory("theta-direct-install").toFile()
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getFilesDir(): File = root.resolve("files").apply { mkdirs() }
            override fun getCacheDir(): File = root.resolve("cache").apply { mkdirs() }
            override fun getNoBackupFilesDir(): File = root.resolve("preferences").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val work = scope.async {
            val manager = PluginManager(context)
            var currentSigners = PluginSigners.UNSIGNED
            var rejectTampered = false
            val store = PluginManager::class.java.getDeclaredField("store").apply { isAccessible = true }.get(manager) as PluginStore
            PluginStore::class.java.getDeclaredField("verifier").apply { isAccessible = true }
                .set(store, PluginSignatureVerifier {
                    if (rejectTampered) throw PluginPackageException("Tampered", PluginFailureReason.SIGNATURE_INVALID)
                    currentSigners
                })
            // Safe mode avoids Android DexClassLoader on synthetic ZIPs while exercising real store/update/trust paths.
            manager.restore(skipPlugins = true)

            val v1File = File(root, "v1-unsigned.apk").apply { writeBytes(codeApk(version = 1L)) }
            val installedV1 = manager.installDirect(v1File)
            assertEquals(1L, installedV1.manifest.versionCode)
            assertEquals(PluginSigners.UNSIGNED, PluginTrustStore(context.filesDir).read("test.open.plugin"))

            // Write plugin data in dataDir.
            val dataFile = context.filesDir.resolve("plugin-data/test.open.plugin/counter.txt").apply {
                parentFile?.mkdirs()
                writeText("42")
            }

            // Direct upgrade from unsigned v1 -> signed v2 without prompt or data loss.
            val signerB = PluginSigners(listOf("b".repeat(64)))
            currentSigners = signerB
            val v2File = File(root, "v2-signed-b.apk").apply { writeBytes(codeApk(version = 2L)) }
            val installedV2 = manager.installDirect(v2File)
            assertEquals(2L, installedV2.manifest.versionCode)
            assertEquals(signerB, PluginTrustStore(context.filesDir).read("test.open.plugin"))
            assertEquals("42", dataFile.readText())
            assertEquals(listOf(1L, 2L), store.versions("test.open.plugin"))

            // Tampered v3 APK is rejected with SIGNATURE_INVALID without disturbing v2.
            rejectTampered = true
            val v3Tampered = File(root, "v3-tampered.apk").apply { writeBytes(codeApk(version = 3L)) }
            val error = try {
                manager.installDirect(v3Tampered)
                null
            } catch (e: PluginPackageException) {
                e
            }
            assertEquals(PluginFailureReason.SIGNATURE_INVALID, error?.reason)
            assertEquals(listOf(1L, 2L), store.versions("test.open.plugin"))

            // Direct no-prompt data ZIP install works too.
            val zipFile = File(root, "demo-data.zip").apply { writeBytes(dataZip()) }
            val dataRecord = manager.installDataDirect(zipFile)
            assertEquals("test.open.data", dataRecord.id)
            assertEquals(1L, dataRecord.state.version)
        }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!work.isCompleted && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.yield()
            }
            assertTrue("direct install test did not finish", work.isCompleted)
            runBlocking { work.await() }
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test fun installConfirmationDialogShowsObjectiveSignedAndUnsignedStatusInEnglish() {
        verifyInstallDialog(chinese = false)
    }

    @Test @Config(qualifiers = "zh-rCN-w360dp-h640dp-mdpi")
    fun installConfirmationDialogShowsObjectiveSignedAndUnsignedStatusInChinese() {
        verifyInstallDialog(chinese = true)
    }

    private fun verifyInstallDialog(chinese: Boolean) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val manifest = PluginManifest("test.ui.plugin", "Demo", "2.0", 2L, 1, "test.Entry")
            val digest = "a".repeat(64)

            // 1. Unsigned APK confirmation shows compact summary, enables install directly, and keeps full details collapsible.
            var unsignedConfirmed = false
            val unsignedStaged = StagedPlugin(File(activity.cacheDir, "u.apk"), manifest, "0".repeat(64), PluginSigners.UNSIGNED)
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    ThetaTheme(systemDark = false) {
                        CodePluginInstallDialog(
                            plugin = unsignedStaged,
                            importSession = PluginImportSession(),
                            isUpdate = false,
                            hostEnvironment = HostEnvironmentStatus(),
                            onOpenAccessibility = {},
                            onConfirm = { _, _, _ -> unsignedConfirmed = true },
                            onDismiss = {},
                        )
                    }
                }
            })
            compose.waitForIdle()
            compose.onNodeWithText(activity.getString(R.string.plugin_install_version_short, "2.0")).assertExists()
            compose.onNodeWithText(
                activity.getString(
                    R.string.plugin_install_summary_source_sig,
                    activity.getString(R.string.plugin_install_source_local_short),
                    activity.getString(R.string.plugin_install_unsigned_short),
                ),
            ).assertExists()
            compose.onNodeWithText(activity.getString(R.string.plugin_install_technical_details)).performScrollTo().performClick()
            compose.onNodeWithText(activity.getString(R.string.open_signer_status_unsigned_title)).assertExists()
            compose.onNodeWithText(activity.getString(R.string.open_signer_unsigned_notice)).assertExists()
            compose.onNodeWithText(activity.getString(R.string.plugin_install_version_code, "2.0", 2L)).assertExists()
            compose.onNodeWithText(
                activity.getString(R.string.plugin_install_source_label, activity.getString(R.string.plugin_install_source_local)),
            ).assertExists()
            compose.onNodeWithText(activity.getString(R.string.install)).assertIsDisplayed().assertIsEnabled().performClick()
            assertTrue(unsignedConfirmed)

            // 2. Signed APK update confirmation shows upgrade summary, enables update directly without checkboxes, and reveals SHA-256 on expand.
            var signedConfirmed = false
            var signedAuthority = false
            val signedStaged = StagedPlugin(File(activity.cacheDir, "s.apk"), manifest, "1".repeat(64), PluginSigners(listOf(digest)))
            val marketEntry = io.github.bytejuno.thetacore.plugin.market.MarketPluginEntry(
                id = manifest.id,
                type = io.github.bytejuno.thetacore.plugin.market.MarketPluginType.CODE,
                name = manifest.name,
                summary = "Demo",
                author = "Author",
                repositoryUrl = "https://example.org/repo",
                reportUrl = "https://example.org/issues",
                revocation = io.github.bytejuno.thetacore.plugin.market.MarketRevocation(false, null),
                versions = emptyList(),
            )
            val marketVersion = io.github.bytejuno.thetacore.plugin.market.MarketVersionEntry(
                version = manifest.version,
                versionCode = manifest.versionCode,
                apiLevel = manifest.apiLevel,
                sha256 = signedStaged.sha256,
                signerFingerprint = digest,
                mirrors = listOf("https://example.org/plugin.apk"),
                reviewSummary = "Reviewed",
                repositoryUrl = "https://example.org/repo",
                commit = "abc123",
                revocation = io.github.bytejuno.thetacore.plugin.market.MarketRevocation(false, null),
            )
            val marketSession = PluginImportSession().apply {
                marketConfirmation = io.github.bytejuno.thetacore.plugin.market.MarketConfirmation(marketEntry, marketVersion) {}
            }
            activity.setContentView(ComposeView(activity).apply {
                setContent {
                    ThetaTheme(systemDark = false) {
                        CodePluginInstallDialog(
                            plugin = signedStaged,
                            importSession = marketSession,
                            isUpdate = true,
                            hostEnvironment = HostEnvironmentStatus(),
                            onOpenAccessibility = {},
                            onConfirm = { _, authority, _ ->
                                signedConfirmed = true
                                signedAuthority = authority
                            },
                            onDismiss = {},
                            previousVersion = "1.0",
                            isOfficialMarket = true,
                        )
                    }
                }
            })
            compose.waitForIdle()
            compose.onNodeWithText(activity.getString(R.string.plugin_install_version_upgrade_short, "1.0", "2.0")).assertExists()
            compose.onNodeWithText(activity.getString(R.string.market_authority_notice)).assertExists()
            compose.onNodeWithText(activity.getString(R.string.plugin_install_technical_details_advanced)).performScrollTo().performClick()
            compose.onNodeWithText(activity.getString(R.string.integrity_notice)).assertExists()
            compose.onNodeWithText(activity.getString(R.string.signer_digest_title)).assertExists()
            compose.onNodeWithText(digest).assertExists()
            compose.onNodeWithText(activity.getString(R.string.open_signer_update_notice)).assertExists()
            if (chinese) {
                assertTrue(activity.getString(R.string.open_signer_status_unsigned_title).contains("未签名"))
            }
            compose.onNodeWithText(activity.getString(R.string.market_update)).assertIsDisplayed().assertIsEnabled().performClick()
            assertTrue(signedConfirmed)
            assertTrue(signedAuthority)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private open class PackageManagerWrapper(private val delegate: PackageManager) : PackageManager() {
        override fun getPackageInfo(packageName: String, flags: Int) = delegate.getPackageInfo(packageName, flags)
        override fun getPackageInfo(versionedPackage: android.content.pm.VersionedPackage, flags: Int) = delegate.getPackageInfo(versionedPackage, flags)
        override fun currentToCanonicalPackageNames(packageNames: Array<out String>) = delegate.currentToCanonicalPackageNames(packageNames)
        override fun canonicalToCurrentPackageNames(packageNames: Array<out String>) = delegate.canonicalToCurrentPackageNames(packageNames)
        override fun getLaunchIntentForPackage(packageName: String) = delegate.getLaunchIntentForPackage(packageName)
        override fun getLeanbackLaunchIntentForPackage(packageName: String) = delegate.getLeanbackLaunchIntentForPackage(packageName)
        override fun getPackageGids(packageName: String) = delegate.getPackageGids(packageName)
        override fun getPackageGids(packageName: String, flags: Int) = delegate.getPackageGids(packageName, flags)
        override fun getPackageUid(packageName: String, flags: Int) = delegate.getPackageUid(packageName, flags)
        override fun getPermissionInfo(permName: String, flags: Int) = delegate.getPermissionInfo(permName, flags)
        override fun queryPermissionsByGroup(permissionGroup: String?, flags: Int) = delegate.queryPermissionsByGroup(permissionGroup, flags)
        override fun getPermissionGroupInfo(groupName: String, flags: Int) = delegate.getPermissionGroupInfo(groupName, flags)
        override fun getAllPermissionGroups(flags: Int) = delegate.getAllPermissionGroups(flags)
        override fun getApplicationInfo(packageName: String, flags: Int) = delegate.getApplicationInfo(packageName, flags)
        override fun getActivityInfo(component: android.content.ComponentName, flags: Int) = delegate.getActivityInfo(component, flags)
        override fun getReceiverInfo(component: android.content.ComponentName, flags: Int) = delegate.getReceiverInfo(component, flags)
        override fun getServiceInfo(component: android.content.ComponentName, flags: Int) = delegate.getServiceInfo(component, flags)
        override fun getProviderInfo(component: android.content.ComponentName, flags: Int) = delegate.getProviderInfo(component, flags)
        override fun getInstalledPackages(flags: Int) = delegate.getInstalledPackages(flags)
        override fun getPackagesHoldingPermissions(permissions: Array<out String>, flags: Int) = delegate.getPackagesHoldingPermissions(permissions, flags)
        override fun checkPermission(permName: String, packageName: String) = delegate.checkPermission(permName, packageName)
        override fun isPermissionRevokedByPolicy(permName: String, packageName: String) = delegate.isPermissionRevokedByPolicy(permName, packageName)
        override fun addPermission(info: android.content.pm.PermissionInfo) = delegate.addPermission(info)
        override fun addPermissionAsync(info: android.content.pm.PermissionInfo) = delegate.addPermissionAsync(info)
        override fun removePermission(permName: String) = delegate.removePermission(permName)
        override fun checkSignatures(packageName1: String, packageName2: String) = delegate.checkSignatures(packageName1, packageName2)
        override fun checkSignatures(uid1: Int, uid2: Int) = delegate.checkSignatures(uid1, uid2)
        override fun getPackagesForUid(uid: Int) = delegate.getPackagesForUid(uid)
        override fun getNameForUid(uid: Int) = delegate.getNameForUid(uid)
        override fun getInstalledApplications(flags: Int) = delegate.getInstalledApplications(flags)
        override fun isInstantApp() = delegate.isInstantApp
        override fun isInstantApp(packageName: String) = delegate.isInstantApp(packageName)
        override fun getInstantAppCookieMaxBytes() = delegate.instantAppCookieMaxBytes
        override fun getInstantAppCookie() = delegate.instantAppCookie
        override fun clearInstantAppCookie() = delegate.clearInstantAppCookie()
        override fun updateInstantAppCookie(cookie: ByteArray?) = delegate.updateInstantAppCookie(cookie)
        override fun getSystemSharedLibraryNames() = delegate.systemSharedLibraryNames
        override fun getSharedLibraries(flags: Int) = delegate.getSharedLibraries(flags)
        override fun getChangedPackages(sequenceNumber: Int) = delegate.getChangedPackages(sequenceNumber)
        override fun getSystemAvailableFeatures() = delegate.systemAvailableFeatures
        override fun hasSystemFeature(featureName: String) = delegate.hasSystemFeature(featureName)
        override fun hasSystemFeature(featureName: String, version: Int) = delegate.hasSystemFeature(featureName, version)
        override fun resolveActivity(intent: android.content.Intent, flags: Int) = delegate.resolveActivity(intent, flags)
        override fun queryIntentActivities(intent: android.content.Intent, flags: Int) = delegate.queryIntentActivities(intent, flags)
        override fun queryIntentActivityOptions(caller: android.content.ComponentName?, specifics: Array<out android.content.Intent>?, intent: android.content.Intent, flags: Int) = delegate.queryIntentActivityOptions(caller, specifics, intent, flags)
        override fun queryBroadcastReceivers(intent: android.content.Intent, flags: Int) = delegate.queryBroadcastReceivers(intent, flags)
        override fun resolveService(intent: android.content.Intent, flags: Int) = delegate.resolveService(intent, flags)
        override fun queryIntentServices(intent: android.content.Intent, flags: Int) = delegate.queryIntentServices(intent, flags)
        override fun queryIntentContentProviders(intent: android.content.Intent, flags: Int) = delegate.queryIntentContentProviders(intent, flags)
        override fun resolveContentProvider(authority: String, flags: Int) = delegate.resolveContentProvider(authority, flags)
        override fun queryContentProviders(processName: String?, uid: Int, flags: Int) = delegate.queryContentProviders(processName, uid, flags)
        override fun getInstrumentationInfo(className: android.content.ComponentName, flags: Int) = delegate.getInstrumentationInfo(className, flags)
        override fun queryInstrumentation(targetPackage: String, flags: Int) = delegate.queryInstrumentation(targetPackage, flags)
        override fun getDrawable(packageName: String, resid: Int, appInfo: ApplicationInfo?) = delegate.getDrawable(packageName, resid, appInfo)
        override fun getActivityIcon(activityName: android.content.ComponentName) = delegate.getActivityIcon(activityName)
        override fun getActivityIcon(intent: android.content.Intent) = delegate.getActivityIcon(intent)
        override fun getActivityBanner(activityName: android.content.ComponentName) = delegate.getActivityBanner(activityName)
        override fun getActivityBanner(intent: android.content.Intent) = delegate.getActivityBanner(intent)
        override fun getDefaultActivityIcon() = delegate.defaultActivityIcon
        override fun getApplicationIcon(info: ApplicationInfo) = delegate.getApplicationIcon(info)
        override fun getApplicationIcon(packageName: String) = delegate.getApplicationIcon(packageName)
        override fun getApplicationBanner(info: ApplicationInfo) = delegate.getApplicationBanner(info)
        override fun getApplicationBanner(packageName: String) = delegate.getApplicationBanner(packageName)
        override fun getActivityLogo(activityName: android.content.ComponentName) = delegate.getActivityLogo(activityName)
        override fun getActivityLogo(intent: android.content.Intent) = delegate.getActivityLogo(intent)
        override fun getApplicationLogo(info: ApplicationInfo) = delegate.getApplicationLogo(info)
        override fun getApplicationLogo(packageName: String) = delegate.getApplicationLogo(packageName)
        override fun getUserBadgedIcon(drawable: android.graphics.drawable.Drawable, user: android.os.UserHandle) = delegate.getUserBadgedIcon(drawable, user)
        override fun getUserBadgedDrawableForDensity(drawable: android.graphics.drawable.Drawable, user: android.os.UserHandle, badgeLocation: android.graphics.Rect?, badgeDensity: Int) = delegate.getUserBadgedDrawableForDensity(drawable, user, badgeLocation, badgeDensity)
        override fun getUserBadgedLabel(label: CharSequence, user: android.os.UserHandle) = delegate.getUserBadgedLabel(label, user)
        override fun getText(packageName: String, resid: Int, appInfo: ApplicationInfo?) = delegate.getText(packageName, resid, appInfo)
        override fun getXml(packageName: String, resid: Int, appInfo: ApplicationInfo?) = delegate.getXml(packageName, resid, appInfo)
        override fun getApplicationLabel(info: ApplicationInfo) = delegate.getApplicationLabel(info)
        override fun getResourcesForActivity(activityName: android.content.ComponentName) = delegate.getResourcesForActivity(activityName)
        override fun getResourcesForApplication(app: ApplicationInfo) = delegate.getResourcesForApplication(app)
        override fun getResourcesForApplication(packageName: String) = delegate.getResourcesForApplication(packageName)
        override fun verifyPendingInstall(id: Int, verificationCode: Int) = delegate.verifyPendingInstall(id, verificationCode)
        override fun extendVerificationTimeout(id: Int, verificationCodeAtTimeout: Int, millisecondsAfterTimeout: Long) = delegate.extendVerificationTimeout(id, verificationCodeAtTimeout, millisecondsAfterTimeout)
        override fun setInstallerPackageName(targetPackage: String, installerPackageName: String?) = delegate.setInstallerPackageName(targetPackage, installerPackageName)
        @Suppress("DEPRECATION")
        override fun getInstallerPackageName(packageName: String) = delegate.getInstallerPackageName(packageName)
        @Suppress("DEPRECATION")
        override fun addPackageToPreferred(packageName: String) = delegate.addPackageToPreferred(packageName)
        @Suppress("DEPRECATION")
        override fun removePackageFromPreferred(packageName: String) = delegate.removePackageFromPreferred(packageName)
        @Suppress("DEPRECATION")
        override fun getPreferredPackages(flags: Int) = delegate.getPreferredPackages(flags)
        @Suppress("DEPRECATION")
        override fun addPreferredActivity(filter: android.content.IntentFilter, match: Int, set: Array<out android.content.ComponentName>?, activity: android.content.ComponentName) = delegate.addPreferredActivity(filter, match, set, activity)
        @Suppress("DEPRECATION")
        override fun clearPackagePreferredActivities(packageName: String) = delegate.clearPackagePreferredActivities(packageName)
        @Suppress("DEPRECATION")
        override fun getPreferredActivities(outFilters: MutableList<android.content.IntentFilter>, outActivities: MutableList<android.content.ComponentName>, packageName: String?) = delegate.getPreferredActivities(outFilters, outActivities, packageName)
        override fun setComponentEnabledSetting(componentName: android.content.ComponentName, newState: Int, flags: Int) = delegate.setComponentEnabledSetting(componentName, newState, flags)
        override fun getComponentEnabledSetting(componentName: android.content.ComponentName) = delegate.getComponentEnabledSetting(componentName)
        override fun setApplicationEnabledSetting(packageName: String, newState: Int, flags: Int) = delegate.setApplicationEnabledSetting(packageName, newState, flags)
        override fun getApplicationEnabledSetting(packageName: String) = delegate.getApplicationEnabledSetting(packageName)
        override fun isSafeMode() = delegate.isSafeMode
        override fun setApplicationCategoryHint(packageName: String, categoryHint: Int) = delegate.setApplicationCategoryHint(packageName, categoryHint)
        override fun getPackageInstaller() = delegate.packageInstaller
        override fun canRequestPackageInstalls() = delegate.canRequestPackageInstalls()
        override fun getPackageArchiveInfo(archiveFilePath: String, flags: PackageInfoFlags): PackageInfo? =
            delegate.getPackageArchiveInfo(archiveFilePath, flags)
    }
}
