package io.github.bytejuno.thetacore.backup

import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

internal enum class BackupSourceRead { APP, ROOT, SKIPPED }

/**
 * Copies one backup source into the staging tree. The app uid is tried first; only when the kernel
 * denies access is the configured root helper asked to stream the same file.
 */
internal class BackupSourceReader(
    private val limits: BackupLimits,
    private val rootAccess: BackupRootAccess? = null,
    private val copyNative: (Path, Path) -> Unit = { source, destination -> copyAsApp(source, destination, limits) },
) {
    fun read(source: Path, destination: Path): BackupSourceRead {
        try {
            copyNative(source, destination)
            return BackupSourceRead.APP
        } catch (denied: AccessDeniedException) {
            Files.deleteIfExists(destination)
            if (rootAccess != null && rootAccess.copyFile(source.toString(), destination, limits.fileBytes)) {
                return BackupSourceRead.ROOT
            }
            return BackupSourceRead.SKIPPED
        }
    }

    companion object {
        private fun copyAsApp(source: Path, destination: Path, limits: BackupLimits) {
            if (Files.size(source) > limits.fileBytes) throw BackupLimitException(BackupLimit.FILE_SIZE)
            Files.newInputStream(source, NOFOLLOW_LINKS).use { input ->
                Files.newOutputStream(destination, CREATE_NEW).use { output ->
                    try {
                        BackupEngine.boundedCopy(input, output, limits.fileBytes)
                    } catch (_: IllegalArgumentException) {
                        throw BackupLimitException(BackupLimit.FILE_SIZE)
                    }
                }
            }
        }
    }
}
