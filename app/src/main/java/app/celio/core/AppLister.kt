package app.celio.core

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.system.exitProcess

/**
 * Se ejecuta con `app_process` en el dispositivo remoto: `pm list` no da nombres ni iconos.
 * Escribe la lista en el archivo indicado, que luego se descarga.
 */
object AppLister {
    const val MAGIC = 0x43454C31 // «CEL1»
    private const val ICON = 96

    @JvmStatic
    fun main(args: Array<String>) {
        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        val packages = systemContext().packageManager
        DataOutputStream(File(args[0]).outputStream().buffered()).use { out ->
            out.writeInt(MAGIC)
            @Suppress("DEPRECATION")
            val installed = packages.getInstalledPackages(0)
            out.writeInt(installed.size)
            for (info in installed) {
                val app = info.applicationInfo
                val paths = app?.paths().orEmpty()
                out.writeUTF(info.packageName)
                out.writeUTF(app?.let { runCatching { it.loadLabel(packages).toString() }.getOrNull() } ?: info.packageName)
                out.writeUTF(info.versionName.orEmpty())
                out.writeBoolean(app != null && app.flags and ApplicationInfo.FLAG_SYSTEM != 0)
                out.writeBoolean(app?.enabled ?: true)
                out.writeInt(paths.size)
                paths.forEach(out::writeUTF)
                out.writeLong(paths.sumOf { File(it).length() })
                val icon = app?.let { icon(it, packages) } ?: ByteArray(0)
                out.writeInt(icon.size)
                out.write(icon)
            }
        }
        // Los hilos de Binder impedirían terminar solo.
        exitProcess(0)
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun systemContext(): Context {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getMethod("systemMain").invoke(null)
        return type.getMethod("getSystemContext").invoke(thread) as Context
    }

    private fun icon(app: ApplicationInfo, packages: PackageManager): ByteArray? = runCatching {
        val drawable = app.loadIcon(packages)
        val bitmap = Bitmap.createBitmap(ICON, ICON, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, ICON, ICON)
        drawable.draw(Canvas(bitmap))
        @Suppress("DEPRECATION")
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.WEBP, 85, it) }.toByteArray()
    }.getOrNull()
}

internal fun ApplicationInfo.paths(): List<String> = listOfNotNull(sourceDir) + splitSourceDirs.orEmpty()
