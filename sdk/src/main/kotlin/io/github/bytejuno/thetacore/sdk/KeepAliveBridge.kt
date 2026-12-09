package io.github.bytejuno.thetacore.sdk

/** A plugin's claim on the host foreground service. Release it when the background work ends. */
interface KeepAliveLease {
    val id: String

    /** Replaces the visible status. Use text that is safe to show in a system notification. */
    fun updateStatus(title: String, detail: String = "")

    /** Releases this claim. Repeated calls are safe. */
    fun release()
}

/** Host-managed foreground execution for an enabled plugin's ongoing work. */
interface KeepAliveBridge {
    /** Whether the bridge is available to this plugin instance. Android still controls service admission. */
    val supported: Boolean

    /** Acquires a plugin-local ID. Acquiring the same ID replaces the previous lease. */
    fun acquire(id: String, title: String, detail: String = ""): KeepAliveLease

    /** A snapshot of the IDs held by this plugin instance. */
    fun activeLeaseIds(): Set<String>
}

object UnsupportedKeepAliveBridge : KeepAliveBridge {
    override val supported = false

    override fun acquire(id: String, title: String, detail: String): KeepAliveLease =
        object : KeepAliveLease {
            override val id = id
            override fun updateStatus(title: String, detail: String) = Unit
            override fun release() = Unit
        }

    override fun activeLeaseIds(): Set<String> = emptySet()
}
