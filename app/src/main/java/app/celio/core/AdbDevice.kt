package app.celio.core

import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class AdbDevice private constructor(
    private val id: Long,
    override val address: String,
    override val isLocal: Boolean,
) : Device {
    override val link = Link.Adb
    override val alive get() = Native.isAlive(id)

    override suspend fun stream(command: String, onData: (Int, ByteArray) -> Unit): Int {
        val shell = withContext(Dispatchers.IO) { Native.shellOpen(id, command) }
        return closing({ Native.shellClose(shell) }) {
            var code = 0
            while (true) {
                val packet = Native.shellRead(shell) ?: break
                val data = packet.copyOfRange(1, packet.size)
                if (packet[0].toInt() == 3) code = data[0].toInt() and 0xFF else onData(packet[0].toInt(), data)
            }
            ensureActive()
            code
        }
    }

    override suspend fun list(path: String) = withContext(Dispatchers.IO) {
        readEntries(Native.list(id, path).inputStream())
    }

    override suspend fun push(source: InputStream, remote: String, onBytes: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val transfer = Native.pushBegin(id, remote, 0b110_100_100)
        var done = false
        try {
            val buffer = ByteArray(BUFFER)
            var total = 0L
            while (true) {
                ensureActive()
                val read = source.read(buffer)
                if (read < 0) break
                Native.pushChunk(transfer, buffer, read)
                total += read
                onBytes(total)
            }
            done = true
            Native.pushEnd(transfer, (System.currentTimeMillis() / 1000).toInt(), true)
        } finally {
            if (!done) Native.pushEnd(transfer, 0, false)
        }
    }

    override suspend fun pull(remote: String, target: OutputStream, onBytes: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val transfer = Native.pullBegin(id, remote)
        try {
            var total = 0L
            while (true) {
                ensureActive()
                val chunk = Native.pullChunk(transfer) ?: break
                target.write(chunk)
                total += chunk.size
                onBytes(total)
            }
        } finally {
            Native.pullEnd(transfer)
        }
    }

    override fun close() = Native.disconnect(id)

    companion object {
        private const val BUFFER = 512 * 1024

        suspend fun connect(host: String, port: Int, key: ByteArray, isLocal: Boolean): AdbDevice =
            withContext(Dispatchers.IO) {
                val id = Native.connect(host, port, key)
                try {
                    ensureActive()
                } catch (e: CancellationException) {
                    Native.disconnect(id)
                    throw e
                }
                AdbDevice(id, "$host:$port", isLocal)
            }
    }
}
