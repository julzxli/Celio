package app.celio.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Este teléfono a través de `su`. Cada orden abre su propio proceso, así que no hay conexión que perder. */
class RootDevice private constructor() : Device {
    override val link = Link.Root
    override val address = "Root"
    override val isLocal = true
    override val alive = true

    override suspend fun stream(command: String, onData: (Int, ByteArray) -> Unit): Int = su(command) { process ->
        process.outputStream.close()
        val turn = Any()
        fun forward(channel: Int, source: InputStream) = launch(Dispatchers.IO) {
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                synchronized(turn) { onData(channel, buffer.copyOf(read)) }
            }
        }
        joinAll(forward(1, process.inputStream), forward(2, process.errorStream))
        process.waitFor()
    }

    override suspend fun list(path: String): List<Entry> {
        // El punto final hace que `find` entre también en los enlaces, como `/sdcard`.
        val folder = quote("${path.trimEnd('/')}/.")
        val result = exec("find $folder -mindepth 1 -maxdepth 1 -exec stat -c '%f %s %Y %n' {} +")
        val entries = parseStat(result.text)
        // Un archivo que desaparece a mitad no invalida el resto de la lista.
        if (entries.isEmpty() && !result.ok) throw IOException("No se puede abrir $path")
        return entries
    }

    override suspend fun push(source: InputStream, remote: String, onBytes: (Long) -> Unit) {
        val target = quote(remote)
        transfer("cat > $target && chmod 644 $target") { process ->
            process.outputStream.use { copy(source, it, onBytes) }
        }
    }

    override suspend fun pull(remote: String, target: OutputStream, onBytes: (Long) -> Unit) =
        transfer("cat ${quote(remote)}") { process ->
            process.outputStream.close()
            process.inputStream.use { copy(it, target, onBytes) }
        }

    /** El motivo que da la orden explica más que una tubería rota, así que va primero. */
    private suspend fun transfer(command: String, move: suspend (Process) -> Unit) = su(command) { process ->
        val broken = try {
            move(process)
            null
        } catch (e: IOException) {
            e
        }
        val reason = process.errorStream.bufferedReader().readText().trim().lines().last()
        if (process.waitFor() != 0) throw IOException(reason.ifEmpty { broken?.message ?: "La copia falló" })
        if (broken != null) throw broken
    }

    override fun close() = Unit

    companion object {
        private suspend fun <T> su(command: String, block: suspend CoroutineScope.(Process) -> T): T {
            val process = try {
                ProcessBuilder("su", "-c", command).start()
            } catch (_: IOException) {
                // KernelSU y APatch esconden `su` a las apps sin permiso: no se distingue de no tener root.
                throw IOException("No hay root, o falta dar permiso a Celio en tu gestor de root")
            }
            return closing(process::destroy) { block(process) }
        }

        /** Magisk pregunta en pantalla; se le deja tiempo a la persona para responder. */
        suspend fun connect(): RootDevice {
            val device = RootDevice()
            val id = withTimeoutOrNull(60_000) { device.exec("id -u") }
                ?: throw IOException("El gestor de root no respondió")
            if (id.text.trim() != "0") throw IOException("El gestor de root denegó el permiso a Celio")
            return device
        }
    }
}

/** Lee líneas de `stat -c '%f %s %Y %n'`: modo en hexadecimal, tamaño, fecha y ruta. */
internal fun parseStat(text: String): List<Entry> = text.lineSequence().mapNotNull { line ->
    val parts = line.split(' ', limit = 4)
    if (parts.size < 4) return@mapNotNull null
    Entry(
        name = parts[3].substringAfterLast('/'),
        mode = parts[0].toIntOrNull(16) ?: return@mapNotNull null,
        size = parts[1].toLongOrNull() ?: return@mapNotNull null,
        modified = parts[2].toLongOrNull() ?: return@mapNotNull null,
    )
}.toList()
