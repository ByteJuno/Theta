package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.os.Binder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.system.exitProcess

internal const val VIRTUAL_SERVICE_TOKEN = "io.github.bytejuno.theta.VirtualDisplay"
internal const val VIRTUAL_SERVICE_OPEN = 1
internal const val VIRTUAL_SERVICE_DESTROY = 16777115

/** Non-daemon Shizuku UserService. Pipes keep large JPEGs off Binder's transaction buffer. */
@Keep
class ShizukuVirtualDisplayService : Binder() {
    private val opened = AtomicBoolean()
    private val created = android.os.SystemClock.elapsedRealtime()
    init {
        // A cancelled bind must not leave an unused service alive indefinitely.
        thread(isDaemon = true, name = "theta-shizuku-open-watch") {
            while (!opened.get()) {
                if (android.os.SystemClock.elapsedRealtime() - created > 30_000) exitProcess(0)
                Thread.sleep(1000)
            }
        }
    }
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == VIRTUAL_SERVICE_DESTROY) exitProcess(0)
        if (code != VIRTUAL_SERVICE_OPEN) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(VIRTUAL_SERVICE_TOKEN)
        check(opened.compareAndSet(false, true))
        val input = requireNotNull(data.readTypedObject(ParcelFileDescriptor.CREATOR))
        val output = requireNotNull(data.readTypedObject(ParcelFileDescriptor.CREATOR))
        thread(name = "theta-shizuku-display") {
            ParcelFileDescriptor.AutoCloseInputStream(input).use { source ->
                ParcelFileDescriptor.AutoCloseOutputStream(output).use { sink -> VirtualDisplayDaemon.serve(source, sink) }
            }
        }
        reply?.writeNoException()
        return true
    }
}
