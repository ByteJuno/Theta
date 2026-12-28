package io.github.bytejuno.thetacore.terminal

import android.content.Context
import android.os.Build
import io.github.bytejuno.thetacore.root.RootBridge
import io.github.bytejuno.thetacore.root.RootOutcome
import io.github.bytejuno.thetacore.root.RootRuntime
import io.github.bytejuno.thetacore.root.SuRootBackend
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.workspace.WorkspaceManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val LINUX_SELF_TEST_COMMAND = "uname -a && id"

private fun mountTablePath(file: File): String = file.absolutePath.replace("\\", "\\134")
    .replace(" ", "\\040").replace("\t", "\\011").replace("\n", "\\012")

internal fun linuxMountMarker(rootfs: File): File = File(rootfs.parentFile, "rootfs-mounts-active")

private val mountLookupScript = """
    is_mounted() {
        while read -r device point rest; do
            [ "${'$'}point" = "${'$'}1" ] && return 0
        done < /proc/mounts
        return 1
    }
""".trimIndent()

internal fun buildLinuxMountScript(rootfs: File, workspace: File, isolated: Boolean = false): String = buildString {
    append("set -e\n").append(mountLookupScript).append('\n')
    append("[ ! -L ").append(shellSingleQuote(rootfs.absolutePath)).append(" ] || exit 125\n")
    // Marker survives app restarts; root permission is required again before destructive removal.
    if (!isolated) append("touch ").append(shellSingleQuote(linuxMountMarker(rootfs).absolutePath)).append('\n')
    listOf("proc" to "/proc", "sys" to "/sys", "dev" to "/dev", "dev/pts" to "/dev/pts", "workspace" to workspace.absolutePath).forEach { (name, source) ->
        val target = File(rootfs, name)
        val quoted = shellSingleQuote(target.absolutePath)
        append("[ ! -L $quoted ] || exit 125\n")
        append("mkdir -p $quoted\n")
        val fresh = isolated && name == "workspace"
        if (!fresh) append("if ! is_mounted ${shellSingleQuote(mountTablePath(target))}; then\n")
        append("    mount --bind ${shellSingleQuote(source)} $quoted\n")
        if (!fresh) append("fi\n")
    }
}

/** Fail before binding anything if this device cannot isolate the manual terminal session. */
internal fun privateLinuxLaunch(rootfs: File, workspace: File, mounts: List<SharedFolder>, launch: String): String {
    val script = buildString {
        append("set -e\nmount --make-rprivate /\n")
        append(buildLinuxMountScript(rootfs, workspace, isolated = true))
        val base = File(rootfs, "shared")
        val quoted = shellSingleQuote(base.absolutePath)
        append("[ ! -L $quoted ] || exit 125\nmkdir -p $quoted\n")
        // The mount points themselves disappear when the last process exits, even after a forced stop.
        append("mount -t tmpfs -o size=1m,mode=755 tmpfs $quoted\n")
        for (folder in mounts) {
            val source = shellSingleQuote(folder.path)
            val target = shellSingleQuote(File(base, folder.name).absolutePath)
            append("[ \"$(realpath $source)\" = $source ] || exit 125\n")
            append("mkdir $target\nmount --bind $source $target\n")
        }
        append(launch)
    }
    return "exec unshare -m sh -c " + shellSingleQuote(script)
}

internal fun buildLinuxUnmountScript(rootfs: File): String = buildString {
    append("set -e\n").append(mountLookupScript).append('\n')
    listOf("workspace", "dev/pts", "dev", "sys", "proc").forEach { name ->
        val target = File(rootfs, name)
        val encoded = shellSingleQuote(mountTablePath(target))
        append("if is_mounted $encoded; then umount -l ${shellSingleQuote(target.absolutePath)}; fi\n")
        append("if is_mounted $encoded; then echo 'Rootfs mount remains' >&2; exit 125; fi\n")
    }
    append("root=${shellSingleQuote(mountTablePath(rootfs))}\n")
    append("""
        while read -r device point rest; do
            case "${'$'}point" in "${'$'}root"|"${'$'}root/"*) echo 'Rootfs still has mounted filesystems' >&2; exit 125;; esac
        done < /proc/mounts
    """.trimIndent()).append('\n')
    append("rm -f ${shellSingleQuote(linuxMountMarker(rootfs).absolutePath)}\n")
}

/** Process-wide owner for local terminal execution and on-demand Linux rootfs management. */
internal class TerminalRuntime(context: Context) {
    private val app = context.applicationContext
    private val rootBridge = RootBridge(SuRootBackend(File(app.noBackupFilesDir, "root-calls")))
    val linuxEnvironment: LinuxEnvironmentManager = LinuxEnvironmentManager(
        File(app.filesDir, "linux-env"),
        unmountRootfs = { rootfs ->
            val result = rootBridge.execute(buildLinuxUnmountScript(rootfs))
            if (result.outcome == RootOutcome.COMPLETED) {
                check(result.exitCode == 0) { "Linux rootfs unmount failed: ${result.stderr}" }
            } else {
                check(!java.nio.file.Files.exists(linuxMountMarker(rootfs).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    "Cannot safely unmount Linux rootfs; grant Root and stop container sessions before removal. ${result.stderr}"
                }
                LinuxEnvironmentManager.assertNoRootfsMounts(rootfs)
            }
        },
    )
    val executor: HostTerminalExecutor = HostTerminalExecutor(
        defaultWorkingDirProvider = { WorkspaceManager.get(app).rootDir },
        localBackend = PosixProcessGroupBackend(File(app.noBackupFilesDir, "terminal-calls")),
        ptyBackend = AndroidPtyBackend(app),
        linuxManager = linuxEnvironment,
        rootBridgeProvider = { rootBridge },
        workspaceProvider = { WorkspaceManager.get(app).rootDir },
        shizukuExecutor = AndroidShizukuCommandExecutor(app),
    )

    fun tools(
        registerWatch: TerminalBgWatchRegistrar? = null,
        cancelWatch: TerminalBgWatchCanceller? = null,
    ): List<Tool> = terminalBuiltInTools(
        bridge = executor,
        linuxManager = linuxEnvironment,
        projects = WorkspaceManager.get(app).projects,
        registerWatch = registerWatch,
        cancelWatch = cancelWatch,
    ) {
        LinuxHostEnvironment(
            supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty(),
            rootReady = RootRuntime.rootReady,
            rootPreviouslyConfirmed = RootRuntime.hasPreviousConfirmation(app),
        )
    }

    suspend fun probeRootAvailable(): Boolean = withContext(Dispatchers.IO) {
        try {
            val result = rootBridge.execute("id -u", 5_000)
            result.outcome == RootOutcome.COMPLETED && result.exitCode == 0 && result.stdout.trim() == "0"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    fun setRecoverySuspended(suspended: Boolean) {
        executor.setRecoverySuspended(suspended)
    }

    companion object {
        @Volatile private var instance: TerminalRuntime? = null

        fun get(context: Context): TerminalRuntime = instance ?: synchronized(this) {
            instance ?: TerminalRuntime(context).also { instance = it }
        }
    }
}
