package app.celio.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AppInfo(
    val id: String,
    val label: String,
    val version: String,
    val system: Boolean,
    val enabled: Boolean,
    val paths: List<String>,
    val size: Long,
    /** WebP que manda [AppLister]; las apps locales cargan el icono al mostrarse. */
    val icon: ByteArray? = null,
    /** App del sistema quitada para este usuario, que se puede recuperar. */
    val removed: Boolean = false,
)

/** Consulta y gestión de apps. Con [device] nulo solo se puede mirar este teléfono. */
object Apps {
    private const val REMOTE = "/data/local/tmp"
    private val validId = Regex("[A-Za-z0-9_.]+")

    suspend fun list(context: Context, device: Device?): List<AppInfo> {
        val installed = if (device == null || device.isLocal) local(context) else remote(context, device)
        val removed = if (device == null) emptyList() else removed(device, installed)
        return (installed + removed).sortedBy { it.label.lowercase() }
    }

    private suspend fun local(context: Context) = withContext(Dispatchers.IO) {
        val packages = context.packageManager
        packages.getInstalledPackages(0).mapNotNull { info ->
            val app = info.applicationInfo ?: return@mapNotNull null
            val paths = app.paths()
            AppInfo(
                id = info.packageName,
                label = app.loadLabel(packages).toString(),
                version = info.versionName.orEmpty(),
                system = app.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                enabled = app.enabled,
                paths = paths,
                size = paths.sumOf { File(it).length() },
            )
        }
    }

    private suspend fun remote(context: Context, device: Device): List<AppInfo> = try {
        val helper = "$REMOTE/celio-lister.apk"
        val result = "$REMOTE/celio-apps.bin"
        val apk = File(context.applicationInfo.sourceDir)
        if (device.exec("stat -c %s $helper").text.trim() != apk.length().toString()) {
            withContext(Dispatchers.IO) { apk.inputStream().use { device.push(it, helper) } }
        }
        device.run("CLASSPATH=$helper app_process / ${AppLister::class.java.name} $result")
        val bytes = ByteArrayOutputStream()
        device.pull(result, bytes)
        device.exec("rm -f $result")
        withContext(Dispatchers.Default) { parse(bytes.toByteArray().inputStream()) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        plain(device)
    }

    private fun parse(source: InputStream): List<AppInfo> {
        val input = DataInputStream(source)
        if (input.readInt() != AppLister.MAGIC) throw IOException("Lista de apps no válida")
        return List(input.readInt()) {
            AppInfo(
                id = input.readUTF(),
                label = input.readUTF(),
                version = input.readUTF(),
                system = input.readBoolean(),
                enabled = input.readBoolean(),
                paths = List(input.readInt()) { input.readUTF() },
                size = input.readLong(),
                icon = ByteArray(input.readInt()).also(input::readFully).takeIf { it.isNotEmpty() },
            )
        }
    }

    /** Plan B si el dispositivo no deja usar `app_process`: solo identificadores. */
    private suspend fun plain(device: Device): List<AppInfo> {
        val system = ids(device.run("pm list packages -s"))
        val disabled = ids(device.run("pm list packages -d"))
        return ids(device.run("pm list packages")).map {
            AppInfo(it, it.substringAfterLast('.').replaceFirstChar(Char::uppercase), "", it in system, it !in disabled, emptyList(), 0)
        }
    }

    private suspend fun removed(device: Device, installed: List<AppInfo>): List<AppInfo> {
        val present = installed.mapTo(HashSet()) { it.id }
        return (ids(device.exec("pm list packages -s -u").text) - present)
            .map { AppInfo(it, it, "", system = true, enabled = false, paths = emptyList(), size = 0, removed = true) }
    }

    private fun ids(text: String) = text.lineSequence().filter { it.startsWith("package:") }
        .mapTo(LinkedHashSet()) { it.removePrefix("package:").trim() }

    fun decodeIcon(bytes: ByteArray) = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

    // `pm` devuelve a veces código 0 aunque falle: manda el texto.
    private suspend fun Device.pm(command: String) {
        val result = exec(command)
        val text = result.text + result.error
        if (!result.ok || "Failure" in text || "Error" in text || "Exception" in text) throw IOException(explain(text))
    }

    private fun checked(app: AppInfo) = app.id.also { require(validId.matches(it)) { "Identificador no válido" } }

    suspend fun uninstall(device: Device, app: AppInfo) =
        device.pm(if (app.system) "pm uninstall --user 0 ${checked(app)}" else "pm uninstall ${checked(app)}")

    suspend fun restore(device: Device, app: AppInfo) = device.pm("cmd package install-existing ${checked(app)}")

    suspend fun setEnabled(device: Device, app: AppInfo, enabled: Boolean) =
        device.pm(if (enabled) "pm enable ${checked(app)}" else "pm disable-user --user 0 ${checked(app)}")

    suspend fun stop(device: Device, id: String) {
        require(validId.matches(id))
        device.run("am force-stop $id")
    }

    suspend fun clear(device: Device, app: AppInfo) = device.pm("pm clear ${checked(app)}")

    suspend fun open(device: Device, app: AppInfo) {
        val result = device.exec("monkey -p ${checked(app)} -c android.intent.category.LAUNCHER 1")
        if ("No activities found" in result.text + result.error) throw IOException("Esta app no tiene pantalla que abrir")
    }

    /** Impide (o permite de nuevo) que la app trabaje en segundo plano. */
    suspend fun setSleeping(device: Device, id: String, sleeping: Boolean) {
        require(validId.matches(id))
        device.run("cmd appops set $id RUN_ANY_IN_BACKGROUND ${if (sleeping) "ignore" else "allow"}")
        // Los cubos de espera existen desde Android 9; si no están, basta lo anterior.
        device.exec("am set-standby-bucket $id ${if (sleeping) "restricted" else "active"}")
        if (sleeping) stop(device, id)
    }

    /** Guarda el APK, o un `.apks` si la app viene en partes. */
    suspend fun extract(context: Context, device: Device?, app: AppInfo, onProgress: (Float) -> Unit): String {
        val paths = app.paths.ifEmpty {
            val source = device ?: throw IOException("Conecta un dispositivo primero")
            source.run("pm path ${checked(app)}").lines().filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }
        }
        val name = buildString {
            append(app.label.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().ifEmpty { app.id })
            if (app.version.isNotBlank()) append(' ').append(app.version.replace(Regex("[^A-Za-z0-9._-]"), "_"))
        }
        val total = app.size.coerceAtLeast(1)
        var before = 0L
        suspend fun read(path: String, target: java.io.OutputStream) {
            var current = 0L
            val report = { bytes: Long ->
                current = bytes
                onProgress(((before + bytes).toFloat() / total).coerceAtMost(1f))
            }
            if (device != null) device.pull(path, target, report)
            else File(path).inputStream().use { source ->
                val buffer = ByteArray(256 * 1024)
                var sum = 0L
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    target.write(buffer, 0, read)
                    sum += read
                    report(sum)
                }
            }
            before += current
        }
        return withContext(Dispatchers.IO) {
            if (paths.size == 1) {
                Downloads.save(context, "$name.apk", "application/vnd.android.package-archive") { read(paths[0], it) }
            } else {
                Downloads.save(context, "$name.apks", "application/octet-stream") { out ->
                    val zip = java.util.zip.ZipOutputStream(out)
                    // Los APK ya van comprimidos: repetirlo solo gasta tiempo.
                    zip.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
                    for (path in paths) {
                        zip.putNextEntry(java.util.zip.ZipEntry(path.substringAfterLast('/')))
                        read(path, zip)
                        zip.closeEntry()
                    }
                    zip.finish()
                }
            }
        }
    }
}

/** Traduce los fallos habituales de `pm`. */
internal fun explain(text: String): String {
    val known = mapOf(
        "DELETE_FAILED_INTERNAL_ERROR" to "Android no deja quitar esta app",
        "DELETE_FAILED_DEVICE_POLICY_MANAGER" to "Es administradora del dispositivo. Quítale ese permiso antes",
        "DELETE_FAILED_USER_RESTRICTED" to "Este usuario no puede desinstalar apps",
        "INSTALL_FAILED_VERSION_DOWNGRADE" to "Ya hay una versión más nueva instalada",
        "INSTALL_FAILED_UPDATE_INCOMPATIBLE" to "La versión instalada tiene otra firma. Desinstálala antes",
        "INSTALL_FAILED_INSUFFICIENT_STORAGE" to "No queda espacio en el dispositivo",
        "INSTALL_FAILED_NO_MATCHING_ABIS" to "La app no es compatible con este procesador",
        "INSTALL_FAILED_OLDER_SDK" to "La app necesita un Android más nuevo",
        "INSTALL_FAILED_DEPRECATED_SDK_VERSION" to "La app es demasiado antigua para este Android",
        "INSTALL_FAILED_USER_RESTRICTED" to "El dispositivo bloquea instalar por ADB. Actívalo en Opciones de desarrollador",
        "INSTALL_FAILED_MISSING_SPLIT" to "Falta una parte de la app",
        "INSTALL_FAILED_VERIFICATION_FAILURE" to "Play Protect rechazó la app",
        "INSTALL_PARSE_FAILED_NO_CERTIFICATES" to "El APK no está firmado",
        "INSTALL_PARSE_FAILED_NOT_APK" to "El archivo no es un APK válido",
        "Cannot disable" to "Android no deja desactivar esta app",
    )
    return known.entries.firstOrNull { it.key in text }?.value
        ?: text.trim().lines().firstOrNull { it.isNotBlank() }?.take(200)
        ?: "El dispositivo no dio motivos"
}
