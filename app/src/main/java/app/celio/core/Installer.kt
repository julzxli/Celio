package app.celio.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Instala `.apk`, `.apks`, `.apkm` y `.xapk`. */
object Installer {
    private const val REMOTE = "/data/local/tmp/celio-install"
    private val abis = listOf("arm64_v8a", "armeabi_v7a", "armeabi", "x86_64", "x86")

    fun name(context: Context, uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "archivo"

    suspend fun install(context: Context, device: Device, uri: Uri, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val copy = File.createTempFile("celio", ".pkg", context.cacheDir)
        try {
            (context.contentResolver.openInputStream(uri) ?: throw IOException("No se pudo abrir el archivo"))
                .use { source -> copy.outputStream().use(source::copyTo) }
            ensureActive()
            val zip = try {
                ZipFile(copy)
            } catch (_: IOException) {
                throw IOException("El archivo no es un APK válido")
            }
            zip.use {
                if (it.getEntry("AndroidManifest.xml") != null) {
                    installParts(device, listOf(Part("base.apk", copy.length()) { copy.inputStream() }), onProgress)
                } else {
                    installBundle(device, it, onProgress)
                }
            }
        } finally {
            copy.delete()
        }
    }

    private class Part(val name: String, val size: Long, val open: () -> java.io.InputStream)

    private suspend fun installBundle(device: Device, zip: ZipFile, onProgress: (Float) -> Unit) {
        val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
        val supported = device.run("getprop ro.product.cpu.abilist").trim().split(',').map { it.replace('-', '_') }
        val apks = entries.filter { it.name.endsWith(".apk") && matches(it, supported) }
        if (apks.isEmpty()) throw IOException("No hay ningún APK dentro del archivo")
        installParts(
            device,
            apks.mapIndexed { i, entry -> Part("$i-${entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")}", entry.size) { zip.getInputStream(entry) } },
            onProgress,
        )
        for (entry in entries) {
            // Datos extra de juegos en los .xapk.
            if (!entry.name.startsWith("Android/obb/") || ".." in entry.name) continue
            val target = "/sdcard/${entry.name}"
            device.run("mkdir -p ${quote(target.substringBeforeLast('/'))}")
            zip.getInputStream(entry).use { device.push(it, target) }
        }
    }

    private fun matches(entry: ZipEntry, supported: List<String>): Boolean {
        val name = entry.name.substringAfterLast('/').replace('-', '_')
        val abi = abis.firstOrNull { name.endsWith("config.$it.apk") || name.endsWith("_$it.apk") } ?: return true
        return abi in supported
    }

    private suspend fun installParts(device: Device, parts: List<Part>, onProgress: (Float) -> Unit) {
        val total = parts.sumOf { it.size }.coerceAtLeast(1)
        var session: String? = null
        try {
            device.run("rm -rf $REMOTE && mkdir -p $REMOTE")
            var before = 0L
            for (part in parts) {
                part.open().use { source ->
                    // El último tramo queda para lo que tarda Android en instalar.
                    device.push(source, "$REMOTE/${part.name}") { onProgress((before + it).toFloat() / total * 0.9f) }
                }
                before += part.size
            }
            val created = device.exec("pm install-create -r")
            val id = Regex("\\[(\\d+)]").find(created.text)?.groupValues?.get(1)
                ?: throw IOException(explain(created.text + created.error))
            session = id
            for (part in parts) {
                val path = "$REMOTE/${part.name}"
                check(device.exec("pm install-write -S \$(stat -c %s $path) $id ${part.name} $path"))
            }
            check(device.exec("pm install-commit $id"))
            session = null
            onProgress(1f)
        } finally {
            withContext(NonCancellable) {
                runCatching {
                    session?.let { device.exec("pm install-abandon $it") }
                    device.exec("rm -rf $REMOTE")
                }
            }
        }
    }

    private fun check(result: Output) {
        if ("Success" !in result.text) throw IOException(explain(result.text + result.error))
    }
}
