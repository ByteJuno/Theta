package io.github.bytejuno.thetacore.screen.virtualdisplay

internal enum class VirtualDisplayChannel { AUTO, ROOT, SHIZUKU }

/** Selection is passive. Never probe a privilege by starting it, or replay a failed write. */
internal class SelectingVirtualDisplayTransport(
    private val channel: () -> VirtualDisplayChannel,
    private val root: VirtualDisplayTransport,
    private val shizuku: VirtualDisplayTransport,
) : VirtualDisplayTransport {
    private fun selected() = when (channel()) {
        VirtualDisplayChannel.AUTO -> root.takeIf { it.ready } ?: shizuku.takeIf { it.ready }
        VirtualDisplayChannel.ROOT -> root.takeIf { it.ready }
        VirtualDisplayChannel.SHIZUKU -> shizuku.takeIf { it.ready }
    }
    override val ready get() = selected() != null
    override suspend fun open() = (selected() ?: throw VirtualDisplayFailure("CHANNEL_NOT_READY")).open()
}

/** A permission rejection is known to precede allocation; retry only once without TRUSTED. */
internal fun <T> createCompatibleVirtualDisplay(create: (Int) -> T): T {
    fun security(error: Throwable): Boolean = when (error) {
        is SecurityException -> true
        is java.lang.reflect.InvocationTargetException -> error.targetException is SecurityException
        else -> false
    }
    val compatible = 1 or 8 or 64 or 256
    try { return create(compatible or 1024) }
    catch (error: Exception) { if (!security(error)) throw error }
    try { return create(compatible) }
    catch (error: Exception) {
        if (security(error)) throw VirtualDisplayFailure("RESTRICTED_BY_OS")
        throw error
    }
}

internal const val VIRTUAL_RESTRICTED_BY_OS = "RESTRICTED_BY_OS"
