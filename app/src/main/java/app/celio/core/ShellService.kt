package app.celio.core

import android.os.ParcelFileDescriptor
import android.system.Os
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Corre dentro de Shizuku, con los permisos de `shell` (o de root). */
class ShellService : IShellService.Stub() {

    override fun destroy() = exitProcess(0)

    override fun exec(command: String): ParcelFileDescriptor = pipeOut { sink ->
        val process = ProcessBuilder("sh", "-c", command).start()
        val out = DataOutputStream(sink)
        fun send(channel: Int, data: ByteArray, length: Int) = synchronized(out) {
            out.writeByte(channel)
            out.writeInt(length)
            out.write(data, 0, length)
            out.flush()
        }

        fun forward(channel: Int, source: InputStream) = thread {
            val buffer = ByteArray(32 * 1024)
            try {
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    send(channel, buffer, read)
                }
            } catch (_: IOException) {
                // La app dejó de escuchar.
                process.destroy()
            }
        }
        process.outputStream.close()
        val readers = listOf(forward(1, process.inputStream), forward(2, process.errorStream))
        // Un paquete vacío de vez en cuando descubre si la app ya cerró su lado.
        while (!process.waitFor(1, TimeUnit.SECONDS)) {
            try {
                send(0, ByteArray(0), 0)
            } catch (_: IOException) {
                process.destroy()
            }
        }
        readers.forEach { it.join() }
        send(3, byteArrayOf(process.exitValue().toByte()), 1)
    }

    override fun list(path: String): ParcelFileDescriptor {
        val names = File(path).list() ?: throw IllegalStateException("No se puede abrir $path")
        return pipeOut { sink ->
            val out = DataOutputStream(BufferedOutputStream(sink))
            for (name in names) {
                val stat = try {
                    Os.lstat("$path/$name")
                } catch (_: Exception) {
                    continue
                }
                val bytes = name.toByteArray()
                out.writeInt(stat.st_mode)
                out.writeLong(stat.st_size)
                out.writeLong(stat.st_mtime)
                out.writeShort(bytes.size)
                out.write(bytes)
            }
            out.flush()
        }
    }

    override fun read(path: String): ParcelFileDescriptor = guarded {
        ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun write(path: String): ParcelFileDescriptor = guarded {
        val mode = ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
        ParcelFileDescriptor.open(File(path), mode).also { runCatching { Os.chmod(path, 0b110_100_100) } }
    }

    /** Binder solo transporta algunas excepciones; `IOException` no es una de ellas. */
    private fun guarded(open: () -> ParcelFileDescriptor) = try {
        open()
    } catch (e: IOException) {
        throw IllegalStateException(e.message)
    }

    private fun pipeOut(write: (OutputStream) -> Unit): ParcelFileDescriptor {
        val (read, sink) = ParcelFileDescriptor.createPipe()
        thread {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(sink).use(write)
            } catch (_: IOException) {
            }
        }
        return read
    }
}

internal fun ParcelFileDescriptor.input() = ParcelFileDescriptor.AutoCloseInputStream(this) as FileInputStream
internal fun ParcelFileDescriptor.output() = ParcelFileDescriptor.AutoCloseOutputStream(this) as FileOutputStream
