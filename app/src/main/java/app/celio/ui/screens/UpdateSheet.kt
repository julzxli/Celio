package app.celio.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.celio.R
import app.celio.ui.GlassButton
import app.celio.ui.Group
import app.celio.ui.Item
import app.celio.ui.LocalHub
import app.celio.ui.LocalPalette
import app.celio.ui.LocalSheets
import app.celio.ui.Text
import app.celio.ui.Type
import app.celio.ui.liquidRing
import app.celio.core.Updater
import app.celio.core.Updater.Step
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Consulta al abrir la app y avisa una vez de cada versión nueva. */
@Composable
fun UpdateWatcher(ready: Boolean) {
    val context = LocalContext.current
    val sheets = LocalSheets.current
    val scope = LocalHub.current.scope
    LaunchedEffect(Unit) { Updater.check(context) }
    LaunchedEffect(ready, Updater.available) {
        if (ready && sheets.current == null && Updater.shouldAnnounce(context)) {
            Updater.announced(context)
            sheets.open { UpdateSheet(scope) }
        }
    }
}

/** Fila que recuerda la versión pendiente. No ocupa nada si no hay ninguna. */
@Composable
fun UpdateItem() {
    val release = Updater.available ?: return
    val sheets = LocalSheets.current
    val scope = LocalHub.current.scope
    Group {
        Item("Actualización disponible", detail = "Versión ${release.version}", icon = R.drawable.ic_download, onClick = { sheets.open { UpdateSheet(scope) } })
    }
}

/** Versión instalada y consulta a mano, para la hoja de Aspecto. */
@Composable
fun VersionRow() {
    val context = LocalContext.current
    val sheets = LocalSheets.current
    val scope = LocalHub.current.scope
    var asked by remember { mutableStateOf(false) }
    val state = when {
        Updater.step == Step.Checking -> "Buscando"
        Updater.problem != null -> Updater.problem
        asked && Updater.available == null -> "Ya tienes la última"
        else -> "Buscar actualizaciones"
    }
    Item(
        "Versión ${Updater.installed(context)}",
        detail = state,
        icon = R.drawable.ic_download,
        onClick = {
            scope.launch {
                Updater.check(context, force = true)
                asked = true
                if (Updater.available != null) sheets.open { UpdateSheet(scope) }
            }
        },
    )
}

/** [scope] vive más que la hoja: cerrarla no corta la descarga. */
@Composable
private fun UpdateSheet(scope: CoroutineScope) {
    val context = LocalContext.current
    val sheets = LocalSheets.current
    val palette = LocalPalette.current
    val release = Updater.available
    if (release == null) {
        Text("Ya tienes la última versión", style = Type.title)
        return
    }
    val start = { scope.launch { Updater.install(context) } }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Updater.canInstall(context)) start()
    }
    Text("Versión ${release.version} disponible", style = Type.title)
    Text(
        "Tienes la ${Updater.installed(context)}. Son ${Formatter.formatShortFileSize(context, release.size)}.",
        color = palette.soft,
    )
    if (release.notes.isNotEmpty()) Text(release.notes.replace(Regex("(?m)^[-*] "), "• "), style = Type.small, maxLines = 14)
    Updater.problem?.let { Text(it, color = palette.accent, style = Type.strong) }
    if (Updater.step == Step.Downloading || Updater.step == Step.Installing) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            // El anillo se cierra a medida que avanza la descarga.
            Box(Modifier.size(34.dp).liquidRing(gap = { 2.6f * (1 - Updater.progress) }))
            Text(if (Updater.step == Step.Installing) "Preparando la instalación" else "Descargando, ${(Updater.progress * 100).toInt()} %")
        }
    } else {
        if (!Updater.canInstall(context)) {
            Text("La primera vez, Android te pedirá permitir que esta app instale actualizaciones.", style = Type.small, color = palette.soft)
        }
        GlassButton(
            "Actualizar ahora",
            { if (Updater.canInstall(context)) start() else permission.launch(Updater.permissionIntent(context)) },
            Modifier.fillMaxWidth(),
            icon = R.drawable.ic_download,
            primary = true,
        )
    }
    GlassButton("Más tarde", sheets::close, Modifier.fillMaxWidth())
}
