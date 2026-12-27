package app.celio.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import app.celio.R
import app.celio.core.AppInfo
import app.celio.core.Apps
import app.celio.core.Device
import app.celio.core.Hub
import app.celio.core.Installer
import app.celio.ui.Empty
import app.celio.ui.Field
import app.celio.ui.GlassButton
import app.celio.ui.Header
import app.celio.ui.Icon
import app.celio.ui.Item
import app.celio.ui.LocalHub
import app.celio.ui.LocalPalette
import app.celio.ui.LocalSheets
import app.celio.ui.Round
import app.celio.ui.RoundButton
import app.celio.ui.Text
import app.celio.ui.Type
import app.celio.ui.glass
import app.celio.ui.press
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class Filter(val label: String) { User("Mías"), System("Del sistema"), Frozen("Desactivadas"), Removed("Quitadas") }

class AppsState {
    val scroll = LazyListState()
    var version = 0
    var apps by mutableStateOf<List<AppInfo>?>(null)
    var error by mutableStateOf<String?>(null)
    var query by mutableStateOf("")
    var filter by mutableStateOf(Filter.User)
    var chosen by mutableStateOf<Set<String>>(emptySet())

    val shown by derivedStateOf {
        apps.orEmpty().filter { app ->
            val kind = when (filter) {
                Filter.User -> !app.system && app.enabled
                Filter.System -> app.system && app.enabled
                Filter.Frozen -> !app.enabled && !app.removed
                Filter.Removed -> app.removed
            }
            kind && (query.isBlank() || app.label.contains(query.trim(), true) || app.id.contains(query.trim(), true))
        }
    }

    suspend fun load(context: Context, device: Device?) {
        error = null
        try {
            apps = Apps.list(context, device)
            chosen = chosen intersect apps.orEmpty().mapTo(HashSet()) { it.id }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "No se pudo leer la lista"
        }
    }
}

/** Trabajo sobre apps que recarga la lista al acabar, salga bien o mal. */
private fun Hub.manage(state: AppsState, title: String, work: suspend (Device) -> String) = launch(title) {
    val target = device ?: throw java.io.IOException("Conecta un dispositivo primero")
    try {
        work(target)
    } finally {
        if (device === target) state.load(context, target)
    }
}

private fun Hub.extract(apps: List<AppInfo>) = launch(if (apps.size == 1) "Extrayendo ${apps[0].label}" else "Extrayendo ${apps.size} apps") { notice ->
    var last = ""
    apps.forEachIndexed { i, app ->
        if (apps.size > 1) notice.detail = app.label
        last = Apps.extract(context, device, app) { notice.progress = (i + it) / apps.size }
    }
    if (apps.size == 1) last else "En Descargas/Celio"
}

@Composable
fun AppsScreen(state: AppsState, goHome: () -> Unit) {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    val context = LocalContext.current
    LaunchedEffect(state, hub.appsChanged) {
        if (state.apps == null || state.version != hub.appsChanged) state.load(context, hub.device)
        state.version = hub.appsChanged
    }
    BackHandler(state.chosen.isNotEmpty()) { state.chosen = emptySet() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) hub.incoming = files
    }

    Page(state.scroll, spacing = 8.dp) {
        item(key = "título") {
            Header("Apps") {
                GlassButton("Instalar", { if (hub.device == null) goHome() else picker.launch(arrayOf("*/*")) }, icon = R.drawable.ic_plus, primary = true)
            }
        }
        if (hub.device?.isLocal == false) item(key = "dispositivo") {
            Text("En ${hub.deviceName}. Mantén pulsada una app para elegir varias.", Modifier.padding(horizontal = 6.dp), style = Type.small, color = LocalPalette.current.soft)
        }
        item(key = "buscar") { Field(state.query, { state.query = it }, "Buscar", Modifier.padding(top = 6.dp), icon = R.drawable.ic_search) }
        item(key = "filtros") {
            if (state.chosen.isEmpty()) Filters(state) else Selection(state)
        }
        val apps = state.apps
        when {
            state.error != null -> item { Empty("No se pudo leer la lista", state.error!!, action = "Repetir", onAction = { hub.manage(state, "Leyendo apps") { "" } }) }
            apps == null -> item { Empty("Leyendo apps", if (hub.device?.isLocal == false) "La primera vez tarda un poco más." else "Un momento.") }
            state.filter == Filter.Removed && hub.device == null -> item { Empty("Sin conexión", "Conecta un dispositivo para recuperar apps quitadas.", action = "Conectar", onAction = goHome) }
            state.shown.isEmpty() -> item { Empty("Nada por aquí", if (state.query.isBlank()) "No hay apps de este tipo." else "Prueba con otro nombre.") }
        }
        items(state.shown, key = { it.id }) { app ->
            val picked = app.id in state.chosen
            val toggle = { state.chosen = if (picked) state.chosen - app.id else state.chosen + app.id }
            AppRow(
                app,
                picked,
                asleep = app.id in hub.sleeping,
                onLongClick = toggle,
                onClick = { if (state.chosen.isEmpty()) sheets.open { AppSheet(state, app, goHome) } else toggle() },
            )
        }
    }
}

@Composable
private fun Filters(state: AppsState) {
    val palette = LocalPalette.current
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (filter in Filter.entries) {
            val active = state.filter == filter
            Box(
                Modifier
                    .semantics { selected = active }
                    .press(role = Role.RadioButton) { state.filter = filter }
                    .clip(Round)
                    .background(if (active) palette.accent else palette.fill)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) { Text(filter.label, style = Type.small, color = if (active) palette.onAccent else palette.ink) }
        }
    }
}

@Composable
private fun Selection(state: AppsState) {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    val apps = state.apps.orEmpty().filter { it.id in state.chosen }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${apps.size} elegidas", Modifier.weight(1f).padding(start = 6.dp), style = Type.strong)
        if (apps.none { it.removed }) RoundButton(R.drawable.ic_download, "Extraer APK", { hub.extract(apps); state.chosen = emptySet() })
        if (hub.device != null && apps.none { it.removed }) {
            RoundButton(R.drawable.ic_moon, "Dormir", {
                hub.manage(state, "Durmiendo ${apps.size} apps") { device ->
                    apps.forEach { Apps.setSleeping(device, it.id, true); hub.remember(it.id, true) }
                    "No trabajarán en segundo plano"
                }
                state.chosen = emptySet()
            })
            RoundButton(R.drawable.ic_trash, "Desinstalar", {
                sheets.confirm("¿Desinstalar ${apps.size} apps?", "En ${hub.deviceName}: " + apps.joinToString { it.label } + ". Se borrarán también sus datos.", "Desinstalar") {
                    hub.manage(state, "Desinstalando ${apps.size} apps") { device ->
                        // Una que falle no debe frenar a las demás.
                        val failed = apps.filter { runCatching { Apps.uninstall(device, it) }.onFailure { e -> if (e is CancellationException) throw e }.isFailure }
                        state.chosen = emptySet()
                        if (failed.isNotEmpty()) throw java.io.IOException("Android no dejó quitar ${failed.joinToString { it.label }}")
                        "Desinstaladas"
                    }
                }
            })
        }
        RoundButton(R.drawable.ic_x, "Cancelar selección", { state.chosen = emptySet() })
    }
}

@Composable
private fun AppRow(app: AppInfo, picked: Boolean, asleep: Boolean, onLongClick: () -> Unit, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .semantics { selected = picked }
            .press(onLongClick = onLongClick, onClick = onClick)
            .fillMaxWidth()
            // Un tinte plano: con cientos de filas, desenfocar cada una frenaría el desplazamiento.
            .clip(RoundedCornerShape(22.dp))
            .background(if (picked) palette.accent.copy(alpha = 0.26f) else palette.glass)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app)
        Column(Modifier.weight(1f)) {
            Text(app.label, maxLines = 1)
            Text(if (app.size > 0) "${size(app.size)}, ${app.id}" else app.id, style = Type.small, color = palette.soft, maxLines = 1)
        }
        if (picked) Icon(R.drawable.ic_check, tint = palette.accent) else if (asleep) Icon(R.drawable.ic_moon, tint = palette.soft, size = 18.dp)
    }
}

@Composable
private fun AppIcon(app: AppInfo) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, app) {
        value = withContext(Dispatchers.IO) {
            runCatching<Bitmap?> {
                if (app.icon != null) Apps.decodeIcon(app.icon)
                else if (app.paths.isEmpty()) null
                else context.packageManager.getApplicationIcon(app.id).toBitmap(128, 128)
            }.getOrNull()?.asImageBitmap()
        }
    }
    val shape = RoundedCornerShape(13.dp)
    val shown = image
    if (shown != null) {
        Image(shown, null, Modifier.size(46.dp).clip(shape))
    } else {
        Box(Modifier.size(46.dp).clip(shape).background(LocalPalette.current.fill), contentAlignment = Alignment.Center) {
            Text(app.label.take(1).uppercase(), style = Type.section, color = LocalPalette.current.soft)
        }
    }
}

@Composable
private fun AppSheet(state: AppsState, app: AppInfo, goHome: () -> Unit) {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    val soft = LocalPalette.current.soft
    val connected = hub.device != null

    fun act(title: String, done: String, work: suspend (Device) -> Unit) {
        sheets.close()
        hub.manage(state, title) {
            work(it)
            done
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        AppIcon(app)
        Column(Modifier.weight(1f)) {
            Text(app.label, style = Type.title, maxLines = 2)
            Text(app.id, style = Type.small, color = soft)
            if (app.size > 0) Text("Versión ${app.version}, ${size(app.size)}", style = Type.small, color = soft)
        }
    }
    if (app.removed) {
        Text("Está quitada para tu usuario, pero sigue en el sistema.", color = soft)
        GlassButton("Recuperar", { act("Recuperando ${app.label}", "Recuperada") { Apps.restore(it, app) } }, Modifier.fillMaxWidth(), primary = true)
        return
    }
    val uninstall = {
        sheets.confirm(
            "¿Desinstalar ${app.label}?",
            "Se quitará de ${hub.deviceName}. " +
                if (app.system) "Es del sistema: se quita solo para tu usuario y podrás recuperarla en «Quitadas». Si el móvil la necesita, puede fallar algo."
                else "Se borrarán también sus datos.",
            "Desinstalar",
        ) { hub.manage(state, "Desinstalando ${app.label}") { Apps.uninstall(it, app); "Desinstalada" } }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassButton("Extraer APK", { sheets.close(); hub.extract(listOf(app)) }, Modifier.weight(1f), icon = R.drawable.ic_download, primary = true)
        if (connected) GlassButton("Desinstalar", uninstall, Modifier.weight(1f), icon = R.drawable.ic_trash)
    }
    if (!connected) {
        Text("Conecta un dispositivo para gestionar apps.", color = soft)
        GlassButton("Conectar", { sheets.close(); goHome() }, Modifier.fillMaxWidth())
        return
    }
    val asleep = app.id in hub.sleeping
    Column {
        if (app.enabled) Item("Abrir", icon = R.drawable.ic_play, trailing = {}, onClick = { act("Abriendo ${app.label}", "Abierta") { Apps.open(it, app) } })
        Item("Forzar detención", icon = R.drawable.ic_square, trailing = {}, onClick = { act("Deteniendo ${app.label}", "Detenida") { Apps.stop(it, app.id) } })
        Item(
            if (asleep) "Despertar" else "Dormir",
            detail = if (asleep) "Podrá volver a trabajar en segundo plano" else "La detiene y le impide trabajar en segundo plano",
            icon = R.drawable.ic_moon,
            trailing = {},
            onClick = {
                act(if (asleep) "Despertando ${app.label}" else "Durmiendo ${app.label}", if (asleep) "Despierta" else "Dormida") {
                    Apps.setSleeping(it, app.id, !asleep)
                    hub.remember(app.id, !asleep)
                }
            },
        )
        Item(
            if (app.enabled) "Desactivar" else "Activar",
            detail = if (app.enabled) "Desaparece del móvil sin borrar nada" else null,
            icon = R.drawable.ic_snowflake,
            trailing = {},
            onClick = { act(if (app.enabled) "Desactivando ${app.label}" else "Activando ${app.label}", if (app.enabled) "Desactivada" else "Activada") { Apps.setEnabled(it, app, !app.enabled) } },
        )
        Item("Borrar datos", icon = R.drawable.ic_eraser, trailing = {}, onClick = {
            sheets.confirm("¿Borrar los datos de ${app.label}?", "Quedará como recién instalada. No se puede deshacer.", "Borrar datos") {
                hub.manage(state, "Borrando datos") { Apps.clear(it, app); "Datos borrados" }
            }
        })
    }
}

/** Confirma qué se instala y dónde. También recibe los APK abiertos desde otras apps. */
@Composable
fun InstallSheet() {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    val context = LocalContext.current
    val files = remember { hub.incoming }
    val names by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { files.map { name(context, it) } } }
    Text(if (files.size == 1) "Instalar app" else "Instalar ${files.size} apps", style = Type.title)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { names.forEach { Text(it, maxLines = 1) } }
    val device = hub.device
    if (device == null) {
        Text("Conecta un dispositivo desde Inicio y vuelve a abrir el archivo.", color = LocalPalette.current.soft)
        GlassButton("Entendido", { hub.incoming = emptyList(); sheets.close() }, Modifier.fillMaxWidth(), primary = true)
        return
    }
    Text("En ${hub.vitals?.model ?: device.address}", color = LocalPalette.current.soft)
    GlassButton(
        "Instalar",
        {
            sheets.close()
            hub.incoming = emptyList()
            hub.launch(if (files.size == 1) "Instalando" else "Instalando ${files.size} apps") { notice ->
                files.forEachIndexed { i, file ->
                    notice.detail = names.getOrNull(i)
                    Installer.install(context.applicationContext, device, file) { notice.progress = (i + it) / files.size }
                }
                hub.appsChanged++
                if (files.size == 1) "Instalada" else "Instaladas"
            }
        },
        Modifier.fillMaxWidth(),
        icon = R.drawable.ic_package,
        primary = true,
    )
    GlassButton("Cancelar", { hub.incoming = emptyList(); sheets.close() }, Modifier.fillMaxWidth())
}

private fun name(context: Context, uri: Uri) = runCatching { Installer.name(context, uri) }.getOrDefault("archivo")
