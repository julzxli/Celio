package app.celio.core

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import app.celio.BuildInfo
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

enum class ShizukuState { Missing, Stopped, NeedsPermission, Ready }

class ShizukuDevice private constructor(
    private val service: IShellService,
    private val args: Shizuku.UserServiceArgs,
    private val connection: ServiceConnection,
) : Device {
    override val link = Link.Shizuku
    override val address = "Shizuku"
    override val isLocal = true
    override val alive get() = service.asBinder().isBinderAlive

    private inline fun <T> call(block: IShellService.() -> T): T = try {
        service.block()
    } catch (_: DeadObjectException) {
        throw IOException("Shizuku se ha detenido")
    } catch (e: IllegalStateException) {
        throw IOException(e.message)
    }

    override suspend fun stream(command: String, onData: (Int, ByteArray) -> Unit): Int {
        val source = withContext(Dispatchers.IO) { call { exec(command) }.input() }
        return closing(source::close) {
            val input = DataInputStream(source.buffered())
            var code = -1
            while (code < 0) {
                val channel = try {
                    input.readUnsignedByte()
                } catch (_: EOFException) {
                    throw IOException("Shizuku cortó la orden")
                }
                val data = ByteArray(input.readInt()).also(input::readFully)
                when (channel) {
                    1, 2 -> onData(channel, data)
                    3 -> code = data[0].toInt() and 0xFF
                }
            }
            code
        }
    }

    override suspend fun list(path: String) = withContext(Dispatchers.IO) {
        call { list(path) }.input().use(::readEntries)
    }

    override suspend fun push(source: InputStream, remote: String, onBytes: (Long) -> Unit) = withContext(Dispatchers.IO) {
        call { write(remote) }.output().use { copy(source, it, onBytes) }
    }

    override suspend fun pull(remote: String, target: OutputStream, onBytes: (Long) -> Unit) = withContext(Dispatchers.IO) {
        call { read(remote) }.input().use { copy(it, target, onBytes) }
    }

    private suspend fun copy(source: InputStream, target: OutputStream, onBytes: (Long) -> Unit) {
        val buffer = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = source.read(buffer)
            if (read < 0) return
            target.write(buffer, 0, read)
            total += read
            onBytes(total)
        }
    }

    override fun close() {
        runCatching { Shizuku.unbindUserService(args, connection, true) }
    }

    companion object {
        const val PACKAGE = "moe.shizuku.privileged.api"

        fun state(context: Context): ShizukuState = when {
            runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> when {
                Shizuku.isPreV11() -> ShizukuState.Missing
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuState.Ready
                else -> ShizukuState.NeedsPermission
            }
            context.packageManager.getLaunchIntentForPackage(PACKAGE) != null -> ShizukuState.Stopped
            else -> ShizukuState.Missing
        }

        suspend fun requestPermission(): Boolean = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val listener = object : Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (continuation.isActive) continuation.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                    }
                }
                Shizuku.addRequestPermissionResultListener(listener)
                continuation.invokeOnCancellation { Shizuku.removeRequestPermissionResultListener(listener) }
                Shizuku.requestPermission(1)
            }
        }

        suspend fun connect(context: Context, onLost: () -> Unit): ShizukuDevice {
            val bound = CompletableDeferred<IShellService>()
            val args = Shizuku.UserServiceArgs(ComponentName(context, ShellService::class.java))
                .daemon(false)
                .processNameSuffix("shell")
                .tag("shell")
                .version(BuildInfo.versionCode(context))
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    if (binder != null && binder.pingBinder()) bound.complete(IShellService.Stub.asInterface(binder))
                }

                override fun onServiceDisconnected(name: ComponentName?) = onLost()
            }
            Shizuku.bindUserService(args, connection)
            val service = withTimeoutOrNull(15_000) { bound.await() }
            if (service == null) {
                runCatching { Shizuku.unbindUserService(args, connection, true) }
                throw IOException("Shizuku no respondió. Reinícialo e inténtalo otra vez")
            }
            return ShizukuDevice(service, args, connection)
        }
    }
}
