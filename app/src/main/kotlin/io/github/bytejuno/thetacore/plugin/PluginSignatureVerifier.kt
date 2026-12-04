package io.github.bytejuno.thetacore.plugin

import android.content.pm.PackageManager
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.zip.ZipFile

private val FINGERPRINT_PATTERN = Regex("[0-9a-f]{64}")
private val APK_SIGNING_BLOCK_MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
private const val ZIP_EOCD_SIGNATURE = 0x06054b50
private const val ZIP_EOCD_MIN_SIZE = 22
private const val ZIP_EOCD_MAX_COMMENT = 65_535

/**
 * Objective APK signer fingerprint set extracted for display and metadata tracking.
 * Empty set represents a valid unsigned APK (local dev / sideload).
 */
internal class PluginSigners(fingerprints: Collection<String>) {
    val sha256: List<String> = Collections.unmodifiableList(fingerprints.distinct().sorted())
    val isUnsigned: Boolean get() = sha256.isEmpty()
    val isSigned: Boolean get() = sha256.isNotEmpty()

    init {
        if (sha256.any { !FINGERPRINT_PATTERN.matches(it) }) {
            throw PluginPackageException("Invalid APK signer fingerprint")
        }
    }

    override fun equals(other: Any?): Boolean = other is PluginSigners && sha256 == other.sha256
    override fun hashCode(): Int = sha256.hashCode()

    companion object {
        val UNSIGNED = PluginSigners(emptyList())
    }
}

internal fun interface PluginSignatureVerifier {
    fun verify(file: File): PluginSigners
}

/**
 * Detects whether an APK contains any signature metadata (APK Signature Scheme v2/v3 signing
 * block immediately before the ZIP Central Directory, or v1 JAR signature entries under META-INF/).
 * Throws [IOException] if [file] is not a readable ZIP archive.
 */
internal fun hasApkSignatureMetadata(file: File): Boolean {
    ZipFile(file).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val name = entries.nextElement().name
            if (isJarSignatureEntry(name)) return true
        }
    }
    return hasApkSigningBlock(file)
}

private fun isJarSignatureEntry(name: String): Boolean {
    val upper = name.uppercase(Locale.ROOT)
    if (!upper.startsWith("META-INF/")) return false
    val leaf = upper.removePrefix("META-INF/")
    if (leaf.isEmpty() || '/' in leaf) return false
    return leaf.endsWith(".SF") ||
        leaf.endsWith(".RSA") ||
        leaf.endsWith(".DSA") ||
        leaf.endsWith(".EC") ||
        leaf.startsWith("SIG-")
}

private fun hasApkSigningBlock(file: File): Boolean {
    RandomAccessFile(file, "r").use { raf ->
        val length = raf.length()
        if (length < ZIP_EOCD_MIN_SIZE) return false
        val maxSearch = minOf(length, (ZIP_EOCD_MIN_SIZE + ZIP_EOCD_MAX_COMMENT).toLong()).toInt()
        val searchStart = length - maxSearch
        val tail = ByteArray(maxSearch)
        raf.seek(searchStart)
        raf.readFully(tail)
        var eocdOffsetInTail = -1
        for (i in tail.size - ZIP_EOCD_MIN_SIZE downTo 0) {
            if (leInt(tail, i) == ZIP_EOCD_SIGNATURE) {
                val commentLength = leUnsignedShort(tail, i + 20)
                if (i + ZIP_EOCD_MIN_SIZE + commentLength == tail.size) {
                    eocdOffsetInTail = i
                    break
                }
            }
        }
        if (eocdOffsetInTail < 0) return false
        val centralDirOffset = leUnsignedInt(tail, eocdOffsetInTail + 16)
        if (centralDirOffset < 32L || centralDirOffset > length) return false
        val magic = ByteArray(APK_SIGNING_BLOCK_MAGIC.size)
        raf.seek(centralDirOffset - APK_SIGNING_BLOCK_MAGIC.size)
        raf.readFully(magic)
        return magic.contentEquals(APK_SIGNING_BLOCK_MAGIC)
    }
}

private fun leUnsignedShort(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

private fun leInt(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 3].toInt() and 0xFF) shl 24)

private fun leUnsignedInt(bytes: ByteArray, offset: Int): Long =
    leInt(bytes, offset).toLong() and 0xFFFF_FFFFL

/**
 * Platform APK signature verifier with open unsigned sideload support (docs/DESIGN.md §3, §4):
 * - Validly signed APKs return their SHA-256 certificate fingerprints for objective display.
 * - Unsigned APKs (no APK Signing Block and no META-INF signature entries) return
 *   [PluginSigners.UNSIGNED] and are permitted.
 * - Signed APKs whose signature fails platform verification (e.g. byte-tampered / corrupted)
 *   are still rejected with [PluginFailureReason.SIGNATURE_INVALID].
 */
internal class PlatformPluginSignatureVerifier(private val packages: PackageManager) : PluginSignatureVerifier {
    @Suppress("DEPRECATION")
    override fun verify(file: File): PluginSigners {
        try {
            val flags = PackageManager.GET_SIGNATURES.toLong() or PackageManager.GET_SIGNING_CERTIFICATES.toLong()
            val info = packages.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(flags))
            if (info != null) {
                val signers = info.signingInfo?.apkContentsSigners
                if (!signers.isNullOrEmpty()) {
                    return PluginSigners(signers.map { signature ->
                        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                            .joinToString("") { "%02x".format(it) }
                    })
                }
                if (hasApkSignatureMetadata(file)) {
                    throw PluginPackageException("APK has no verified current signers", PluginFailureReason.SIGNATURE_INVALID)
                }
                return PluginSigners.UNSIGNED
            }
            if (hasApkSignatureMetadata(file)) {
                throw PluginPackageException("APK signature verification failed", PluginFailureReason.SIGNATURE_INVALID)
            }
            // No signature block/entries found: allow genuinely unsigned APK as long as its archive parses cleanly.
            val unsignedInfo = packages.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(0L))
                ?: throw PluginPackageException("APK archive verification failed", PluginFailureReason.SIGNATURE_INVALID)
            if (unsignedInfo.applicationInfo == null) {
                throw PluginPackageException("Missing APK application information", PluginFailureReason.SIGNATURE_INVALID)
            }
            return PluginSigners.UNSIGNED
        } catch (error: IOException) {
            throw PluginPackageException("APK signature verification failed: ${error.message}", PluginFailureReason.SIGNATURE_INVALID, error)
        } catch (error: RuntimeException) {
            // Preserve the package-error contract consumed by the import UI.
            throw PluginPackageException("APK signature verification failed: ${error.message}", PluginFailureReason.SIGNATURE_INVALID, error)
        }
    }
}
