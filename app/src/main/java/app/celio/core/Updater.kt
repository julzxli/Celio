package app.celio.core

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import app.celio.BuildInfo
import app.celio.R
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Una versión publicada en GitHub Releases. */
class Release(val version: String, val notes: String, val url: String, val size: Long, val sha256: String) {
    companion object {
        /** Lee la respuesta de `releases/latest`. Nulo si no trae un APK con su huella. */
        fun parse(json: String): Release? {
            val root = JSONObject(json)
            val assets = root.getJSONArray("assets")
            val apk = (0 until assets.length()).map(assets::getJSONObject)
                .firstOrNull { it.getString("name").endsWith(".apk") } ?: return null
            val digest = apk.optString("digest")
            if (!digest.startsWith("sha256:")) return null
            return Release(
                root.getString("tag_name").removePrefix("v"),
                if (root.isNull("body")) "" else root.getString("body").trim(),
                apk.getString("browser_download_url"),
                apk.getLong("size"),
                digest.removePrefix("sha256:").lowercase(),
            )
        }

        /** Compara por números: 1.10.0 es más nueva que 1.9.0. */
        fun isNewer(candidate: String, installed: String): Boolean {
            val new = candidate.split('.').map { it.toIntOrNull() ?: return false }
            val old = installed.split('.').map { it.toIntOrNull() ?: return false }
            for (i in 0 until maxOf(new.size, old.size)) {
                val difference = new.getOrElse(i) { 0 } - old.getOrElse(i) { 0 }
                if (difference != 0) return difference > 0
            }
            return false
        }
    }
}

/** Busca versiones nuevas en GitHub, las descarga, las comprueba y pide a Android que las instale. */
object Updater {
    enum class Step { Idle, Checking, Downloading, Installing }

    private const val EVERY = 6 * 60 * 60 * 1000L

    var available by mutableStateOf<Release?>(null)
        private set
    var step by mutableStateOf(Step.Idle)
        private set
    var progress by mutableStateOf(0f)
        private set
    var problem by mutableStateOf<String?>(null)
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun installed(context: Context) = BuildInfo.versionName(context)

    /** Si toca avisar sin que lo pidan: una vez por versión. Después queda la fila de Inicio. */
    fun shouldAnnounce(context: Context) = available?.let { it.version != prefs(context).getString("announced", null) } ?: false

    fun announced(context: Context) = prefs(context).edit { putString("announced", available?.version) }

    /** Sin [force], consulta como mucho cada seis horas y los fallos de red no molestan. */
    suspend fun check(context: Context, force: Boolean = false) {
        if (step != Step.Idle) return
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        prefs.getString("last", null)?.let { offer(context, it) }
        if (!force && now - prefs.getLong("checked", 0) in 0 until EVERY) return
        step = Step.Checking
        problem = null
        try {
            val answer = withContext(Dispatchers.IO) {
                open(context.getString(R.string.updates_url)).use { it.inputStream.bufferedReader().readText() }
            }
            offer(context, answer)
            prefs.edit { putLong("checked", now).putString("last", answer) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (force) problem = "No se pudo consultar: ${error.message ?: "sin conexión"}"
        } finally {
            step = Step.Idle
        }
    }

    private fun offer(context: Context, json: String) {
        available = Release.parse(json)?.takeIf { Release.isNewer(it.version, installed(context)) }
    }

    /** Android exige permitir a cada app que instale otras. Devuelve falso si hay que pedirlo. */
    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun permissionIntent(context: Context) =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

    suspend fun install(context: Context) {
        val release = available ?: return
        if (step != Step.Idle) return
        val app = context.applicationContext
        problem = null
        progress = 0f
        step = Step.Downloading
        try {
            withContext(Dispatchers.IO) {
                val file = File(app.cacheDir, "update.apk")
                try {
                    download(release, file)
                    verify(app, file)
                    withContext(Dispatchers.Main) { step = Step.Installing }
                    commit(app, file)
                } finally {
                    file.delete()
                }
            }
        } catch (error: CancellationException) {
            step = Step.Idle
            throw error
        } catch (error: Exception) {
            fail(error.message ?: "No se pudo actualizar")
        }
    }

    private suspend fun download(release: Release, file: File) = open(release.url).use { connection ->
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        connection.inputStream.use { input ->
            file.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val length = input.read(buffer)
                    if (length < 0) break
                    done += length
                    if (done > release.size) throw IOException("La descarga no coincide con la publicada")
                    digest.update(buffer, 0, length)
                    output.write(buffer, 0, length)
                    progress = done.toFloat() / release.size
                }
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (hash != release.sha256) throw IOException("La descarga no coincide con la publicada")
    }

    @Suppress("DEPRECATION")
    private fun verify(context: Context, file: File) {
        val manager = context.packageManager
        val next = manager.getPackageArchiveInfo(file.path, 0) ?: throw IOException("El archivo descargado no es una app")
        val current = manager.getPackageInfo(context.packageName, 0)
        if (next.packageName != context.packageName) throw IOException("El archivo descargado es de otra app")
        if (PackageInfoCompat.getLongVersionCode(next) <= PackageInfoCompat.getLongVersionCode(current))
            throw IOException("La versión publicada no es más nueva que esta")
    }

    /** La firma la comprueba Android: solo acepta la misma con la que se instaló la app. */
    private fun commit(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("update.apk", 0, file.length()).use { output ->
                file.inputStream().use { it.copyTo(output) }
                session.fsync(output)
            }
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(context, UpdateReceiver::class.java)
            session.commit(PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender)
        }
    }

    internal fun fail(reason: String?) {
        problem = reason
        step = Step.Idle
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        if (connection.responseCode != 200) {
            val code = connection.responseCode
            connection.disconnect()
            throw IOException(if (code == 404) "no hay versiones publicadas" else "GitHub respondió $code")
        }
        return connection
    }

    private inline fun <T> HttpURLConnection.use(block: (HttpURLConnection) -> T): T = try {
        block(this)
    } finally {
        disconnect()
    }
}

/** Respuesta del instalador de Android. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Updater.fail(null)
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.fail(null)
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                Updater.fail("Esta copia tiene otra firma. Desinstálala e instala la nueva a mano")
            PackageInstaller.STATUS_FAILURE_STORAGE -> Updater.fail("No hay espacio suficiente")
            else -> Updater.fail("Android no pudo instalarla")
        }
    }
}
