package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import rikka.shizuku.Shizuku
import java.util.UUID
import kotlin.concurrent.thread

internal class ShizukuVirtualDisplayTransport(private val context: Context) : VirtualDisplayTransport {
    override val ready get() = ShizukuAccess.confirmed()
    override suspend fun open(): VirtualDisplayConnection {
        if (!ready) throw VirtualDisplayFailure("SHIZUKU_NOT_CONFIRMED")
        val args = Shizuku.UserServiceArgs(ComponentName(context, ShizukuVirtualDisplayService::class.java))
            .daemon(false).processNameSuffix("virtual_display").tag("virtual-" + UUID.randomUUID()).version(1)
        val connected = CompletableDeferred<IBinder>()
        val dead = CompletableDeferred<Unit>()
        val callback = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                runCatching { binder.linkToDeath({ dead.complete(Unit) }, 0) }
                    .onFailure { dead.complete(Unit) }
                connected.complete(binder)
            }
            override fun onServiceDisconnected(name: ComponentName) { dead.complete(Unit) }
        }
        try {
            withContext(Dispatchers.Main.immediate) { Shizuku.bindUserService(args, callback) }
            val binder = withTimeout(20_000) { connected.await() }
            return ShizukuDisplayConnection(binder, dead) {
                withContext(Dispatchers.Main.immediate) { Shizuku.unbindUserService(args, callback, true) }
            }
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                withContext(Dispatchers.Main.immediate) {
                    runCatching { Shizuku.unbindUserService(args, callback, true) }
                }
                // If the service was delivered, failed pipe setup still owns its cleanup.
                if (connected.isCompleted) {
                    val service = connected.await()
                    while (service.isBinderAlive && !dead.isCompleted) delay(20)
                }
            }
            if (error is CancellationException) throw error
            throw VirtualDisplayFailure("SHIZUKU_START_FAILED")
        }
    }
}

private class ShizukuDisplayConnection(private val binder: IBinder, private val dead: CompletableDeferred<Unit>,
    private val unbind: suspend () -> Unit) : VirtualDisplayConnection {
    private val commands = ParcelFileDescriptor.createPipe()
    private val responses = ParcelFileDescriptor.createPipe()
    private val output = ParcelFileDescriptor.AutoCloseOutputStream(commands[1])
    private val input = ParcelFileDescriptor.AutoCloseInputStream(responses[0])
    private val replies = Channel<JsonObject>(1)
    init {
        val request = Parcel.obtain(); val response = Parcel.obtain()
        try {
            request.writeInterfaceToken(VIRTUAL_SERVICE_TOKEN)
            request.writeTypedObject(commands[0], 0); request.writeTypedObject(responses[1], 0)
            check(binder.transact(VIRTUAL_SERVICE_OPEN, request, response, 0))
            response.readException()
        } catch (error: Throwable) {
            output.close(); input.close(); throw error
        } finally {
            commands[0].close(); responses[1].close(); request.recycle(); response.recycle()
        }
    }
    private val reader = thread(isDaemon = true, name = "theta-shizuku-replies") {
        try {
            input.use { source -> while (true) {
                val line = VirtualDisplayProtocol.readLine(source, VirtualDisplayProtocol.RESPONSE_BYTES) ?: break
                check(replies.trySend(Json.parseToJsonElement(line).jsonObject).isSuccess)
            } }
        } catch (_: Exception) { requestStop() }
        finally { replies.close() }
    }
    override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?): JsonObject {
        val encoded = VirtualDisplayProtocol.encode(command, size)
        var sent = false
        try {
            return withTimeout(25_000) {
                withContext(Dispatchers.IO) { sent = true; output.write((encoded + "\n").toByteArray()); output.flush() }
                replies.receive()
            }
        } catch (cancelled: CancellationException) { requestStop(); throw cancelled }
        catch (_: Exception) { throw VirtualDisplayFailure("CHANNEL_LOST", sent && command.writes) }
    }
    override fun requestStop() { runCatching { output.close() } } // EOF triggers shared engine cleanup.
    override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        requestStop()
        // EOF is only a stop request. Retain resource ownership until Binder death and reader exit.
        while (binder.isBinderAlive && !dead.isCompleted) delay(20)
        while (reader.isAlive) delay(20)
        runCatching { unbind() }
        replies.cancel()
    }
}
