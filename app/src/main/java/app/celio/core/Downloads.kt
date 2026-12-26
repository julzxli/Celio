package app.celio.core

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Guarda en `Descargas/Celio` y borra lo que quede a medias. */
object Downloads {
    suspend fun save(context: Context, name: String, mime: String, write: suspend (OutputStream) -> Unit): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val folder = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("No hay almacenamiento")
            val file = File(folder, name)
            try {
                file.outputStream().use { write(it) }
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
            return file.path
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Celio")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("No se pudo crear $name")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("No se pudo abrir $name")).use { write(it) }
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return "Descargas/Celio/$name"
    }
}
