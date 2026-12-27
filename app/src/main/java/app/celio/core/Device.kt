package app.celio.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class Output(val text: String, val error: String, val code: Int) {
    val ok get() = code == 0

    /** Lo que conviene enseñar cuando algo falla. */
    val reason get() = error.ifBlank { text }.trim().lines().lastOrNull().orEmpty().ifEmpty { "Código de salida $code" }
}

class Entry(val name: String, val mode: Int, val size: Long, val modified: Long) {
    private val kind get() = mode and 0xF000
    val isLink get() = kind == 0xA000
    val isDirectory get() = kind == 0x4000 || isLink
}

enum class Link { Shizuku, Root, Adb }

/** Un Android al que se le pueden dar órdenes, venga por ADB, por Shizuku o por root. */
interface Device {
    val link: Link
    val address: String

    /** Es el teléfono en el que corre Celio. */
    val isLocal: Boolean
    val alive: Boolean

    /** Ejecuta y entrega cada trozo por canal (1 salida, 2 error). Devuelve el código de salida. */
    suspend fun stream(command: String, onData: (channel: Int, data: ByteArray) -> Unit): Int
    suspend fun list(path: String): List<Entry>
    suspend fun push(source: InputStream, remote: String, onBytes: (Long) -> Unit = {})
    suspend fun pull(remote: String, target: OutputStream, onBytes: (Long) -> Unit = {})
    fun close()
}

suspend fun Device.exec(command: String): Output = withContext(Dispatchers.IO) {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val code = stream(command) { channel, data -> (if (channel == 2) err else out).write(data) }
    Output(out.toString("UTF-8"), err.toString("UTF-8"), code)
}

/** Como [exec], pero lanza si la orden falla. */
suspend fun Device.run(command: String): String {
    val result = exec(command)
    if (!result.ok) throw IOException(result.reason)
    return result.text
}

/**
 * Lecturas bloqueantes que se pueden cancelar: [close] se llama siempre al terminar y,
 * si la corrutina se cancela antes, desde otro hilo para despertar la lectura.
 */
internal suspend fun <T> closing(close: () -> Unit, block: suspend CoroutineScope.() -> T): T = withContext(Dispatchers.IO) {
    val closer = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            close()
        }
    }
    try {
        block()
    } catch (e: Exception) {
        ensureActive()
        throw e
    } finally {
        closer.cancel()
    }
}

/** Copia con avance que se puede cancelar. */
internal suspend fun copy(source: InputStream, target: OutputStream, onBytes: (Long) -> Unit) {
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

/** Entrecomilla para `sh`. */
fun quote(text: String) = "'" + text.replace("'", "'\\''") + "'"

/** Formato común de listados del núcleo y del servicio de Shizuku. */
internal fun readEntries(source: InputStream): List<Entry> {
    val input = DataInputStream(source.buffered())
    val entries = ArrayList<Entry>()
    while (true) {
        val mode = try {
            input.readInt()
        } catch (_: EOFException) {
            return entries
        }
        val size = input.readLong()
        val modified = input.readLong()
        val name = ByteArray(input.readUnsignedShort()).also(input::readFully)
        entries += Entry(String(name), mode, size, modified)
    }
}
