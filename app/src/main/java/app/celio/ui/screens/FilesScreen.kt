package app.celio.ui.screens

import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.celio.R
import app.celio.core.Device
import app.celio.core.Downloads
import app.celio.core.Entry
import app.celio.core.Hub
import app.celio.core.Installer
import app.celio.core.explain
import app.celio.core.exec
import app.celio.core.quote
import app.celio.core.run
import app.celio.ui.Empty
import app.celio.ui.Field
import app.celio.ui.GlassButton
import app.celio.ui.Header
import app.celio.ui.Icon
import app.celio.ui.LocalHub
import app.celio.ui.LocalPalette
import app.celio.ui.LocalSheets
import app.celio.ui.RoundButton
import app.celio.ui.Text
import app.celio.ui.Type
import app.celio.ui.press
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ROOT = "/sdcard"

class FilesState {
    val scroll = LazyListState()
    var path by mutableStateOf(ROOT)
    var entries by mutableStateOf<List<Entry>?>(null)
    var error by mutableStateOf<String?>(null)

    suspend fun load(device: Device) {
        val asked = path
        try {
            // La barra final hace que se siga el enlace de /sdcard.
            val found = device.list("$asked/").sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            if (path == asked) {
                entries = found
                error = null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (path == asked) error = e.message ?: "No se puede abrir"
        }
    }

    fun go(target: String) {
        path = target
        entries = null
        error = null
        scroll.requestScrollToItem(0)
    }

    fun up() = go(path.substringBeforeLast('/').ifEmpty { "/" })
}

private fun Hub.onFiles(state: FilesState, title: String, work: suspend (Device, app.celio.core.Notice) -> String) = launch(title) { notice ->
    val target = device ?: throw IOException("Conecta un dispositivo primero")
    try {
        work(target, notice)
    } finally {
        if (device === target) state.load(target)
    }
}

@Composable
fun FilesScreen(state: FilesState, goHome: () -> Unit) {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    val context = LocalContext.current
    val device = hub.device
    val palette = LocalPalette.current

    LaunchedEffect(device, state.path) { if (device != null) state.load(device) }
    BackHandler(device != null && state.path != ROOT && state.path != "/") { state.up() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        val folder = state.path
        if (files.isNotEmpty()) hub.onFiles(state, if (files.size == 1) "Enviando" else "Enviando ${files.size} archivos") { target, notice ->
            files.forEachIndexed { i, uri ->
                val name = withContext(Dispatchers.IO) { Installer.name(context, uri) }.replace('/', '_')
                notice.detail = name
                withContext(Dispatchers.IO) {
                    val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r") ?: throw IOException("No se pudo abrir $name")
                    descriptor.use {
                        val total = it.length.coerceAtLeast(1)
                        it.createInputStream().use { source ->
                            target.push(source, "$folder/$name") { sent -> notice.progress = (i + (sent.toFloat() / total).coerceAtMost(1f)) / files.size }
                        }
                    }
                }
            }
            "En $folder"
        }
    }

    Page(state.scroll, spacing = 8.dp) {
        item(key = "título") {
            Header("Archivos") {
                if (device != null) {
                    RoundButton(R.drawable.ic_folder_plus, "Carpeta nueva", { sheets.open { FolderSheet(state) } })
                    GlassButton("Enviar", { picker.launch(arrayOf("*/*")) }, icon = R.drawable.ic_upload, primary = true)
                }
            }
        }
        if (device == null) {
            item { Empty("Sin conexión", "Conecta un dispositivo para mover archivos entre los dos.", action = "Conectar", onAction = goHome) }
            return@Page
        }
        item(key = "ruta") {
            Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(R.drawable.ic_arrow_up, "Subir una carpeta", state::up, enabled = state.path != "/")
                Text(state.path, Modifier.weight(1f), color = palette.soft, maxLines = 2)
            }
        }
        val entries = state.entries
        when {
            state.error != null -> item { Empty("No se puede abrir", state.error!!) }
            entries == null -> item { Text("Abriendo", Modifier.padding(20.dp), color = palette.soft) }
            entries.isEmpty() -> item { Empty("Carpeta vacía", "Toca Enviar para copiar algo aquí.") }
            else -> items(entries, key = { it.name }) { entry ->
                val full = "${state.path.trimEnd('/')}/${entry.name}"
                Row(
                    Modifier
                        .press(
                            onLongClick = { sheets.open { EntrySheet(state, entry, full) } },
                            onClick = { if (entry.isDirectory) state.go(full) else sheets.open { EntrySheet(state, entry, full) } },
                        )
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(palette.glass)
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon(entry), tint = if (entry.isDirectory) palette.accent else palette.soft)
                    Column(Modifier.weight(1f)) {
                        Text(entry.name, maxLines = 1)
                        if (!entry.isDirectory) Text(size(entry.size), style = Type.small, color = palette.soft)
                    }
                }
            }
        }
    }
}

private fun mime(name: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

private fun icon(entry: Entry): Int {
    if (entry.isDirectory) return R.drawable.ic_folder
    val type = mime(entry.name)
    return when {
        entry.name.endsWith(".apk", true) -> R.drawable.ic_package
        type.startsWith("image/") -> R.drawable.ic_image
        type.startsWith("video/") -> R.drawable.ic_film
        type.startsWith("audio/") -> R.drawable.ic_file_music
        type.contains("zip") || type.contains("compressed") -> R.drawable.ic_file_archive
        else -> R.drawable.ic_file
    }
}

@Composable
private fun EntrySheet(state: FilesState, entry: Entry, full: String) {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    val soft = LocalPalette.current.soft
    Text(entry.name, style = Type.title, maxLines = 3)
    val date = remember(entry) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.modified * 1000)) }
    Text(if (entry.isDirectory) date else "${size(entry.size)}, $date", color = soft)
    if (!entry.isDirectory) {
        GlassButton(
            "Traer a este teléfono",
            {
                sheets.close()
                hub.onFiles(state, "Trayendo ${entry.name}") { device, notice ->
                    Downloads.save(hub.context, entry.name, mime(entry.name)) { out ->
                        device.pull(full, out) { notice.progress = (it.toFloat() / entry.size.coerceAtLeast(1)).coerceAtMost(1f) }
                    }
                }
            },
            Modifier.fillMaxWidth(),
            icon = R.drawable.ic_download,
            primary = true,
        )
        if (entry.name.endsWith(".apk", true)) GlassButton(
            "Instalar",
            {
                sheets.close()
                hub.onFiles(state, "Instalando ${entry.name}") { device, _ ->
                    // El instalador del sistema no puede leer /sdcard; sí esta carpeta.
                    val copy = "/data/local/tmp/celio-file.apk"
                    device.run("cp ${quote(full)} $copy")
                    val result = device.exec("pm install -r $copy; rm -f $copy")
                    if ("Success" !in result.text) throw IOException(explain(result.text + result.error))
                    hub.appsChanged++
                    "Instalada"
                }
            },
            Modifier.fillMaxWidth(),
            icon = R.drawable.ic_package,
        )
    }
    GlassButton(
        "Eliminar",
        {
            sheets.confirm("¿Eliminar ${entry.name}?", if (entry.isDirectory && !entry.isLink) "Se borrará con todo lo que contiene. No se puede deshacer." else "No se puede deshacer.", "Eliminar") {
                hub.onFiles(state, "Eliminando") { device, _ ->
                    device.run("rm -rf ${quote(full)}")
                    "${entry.name} eliminado"
                }
            }
        },
        Modifier.fillMaxWidth(),
        icon = R.drawable.ic_trash,
    )
}

@Composable
private fun FolderSheet(state: FilesState) {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    var name by remember { mutableStateOf("") }
    val valid = name.isNotBlank() && '/' !in name && name != "." && name != ".."
    Text("Carpeta nueva", style = Type.title)
    Field(name, { name = it }, "Nombre", icon = R.drawable.ic_folder)
    GlassButton(
        "Crear",
        {
            val target = "${state.path.trimEnd('/')}/${name.trim()}"
            sheets.close()
            hub.onFiles(state, "Creando carpeta") { device, _ ->
                device.run("mkdir ${quote(target)}")
                "Creada"
            }
        },
        Modifier.fillMaxWidth(),
        primary = true,
        enabled = valid,
    )
}
