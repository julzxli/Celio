package app.celio.ui.screens

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.celio.R
import app.celio.core.Device
import app.celio.core.Discovery
import app.celio.core.Hub
import app.celio.core.Link
import app.celio.core.Nearby
import app.celio.core.ShizukuDevice
import app.celio.core.ShizukuState
import app.celio.core.Updater
import app.celio.pair.PairingService
import app.celio.ui.Field
import app.celio.ui.GlassButton
import app.celio.ui.Group
import app.celio.ui.Header
import app.celio.ui.Item
import app.celio.ui.LocalHub
import app.celio.ui.LocalPalette
import app.celio.ui.LocalSheets
import app.celio.ui.Look
import app.celio.ui.Mode
import app.celio.ui.OPEN
import app.celio.ui.Round
import app.celio.ui.RoundButton
import app.celio.ui.Segments
import app.celio.ui.Text
import app.celio.ui.Tone
import app.celio.ui.Type
import app.celio.ui.glass
import app.celio.ui.liquid.LiquidToggle
import app.celio.ui.liquidRing
import app.celio.ui.press
import com.kyant.backdrop.backdrops.emptyBackdrop
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun HomeScreen(look: Look, onReplayIntro: () -> Unit) {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    val context = LocalContext.current
    var network by rememberSaveable { mutableStateOf(false) }

    if (network) {
        BackHandler { network = false }
        NetworkScreen(onBack = { network = false })
        return
    }

    val discovery = remember { Discovery(context) }
    DisposableEffect(Unit) {
        discovery.start()
        onDispose(discovery::stop)
    }
    LaunchedEffect(hub.device) { if (hub.device != null) hub.loadVitals() }

    val device = hub.device
    Page {
        item {
            Header("Celio") {
                RoundButton(R.drawable.ic_palette, "Aspecto", { sheets.open { LookSheet(look, onReplayIntro) } })
            }
        }
        if (Updater.available != null) item { UpdateItem() }
        item { Status(hub, device) }
        if (device != null) {
            item { Tanks(hub) }
            item { Connected(hub, device, onNetwork = { network = true }) }
        } else {
            item { Choices(hub, onNetwork = { network = true }) }
            item { NearbyDevices(hub, discovery) }
        }
    }
}

/** El anillo cuenta el estado: abierto sin conexión, agitado al conectar, cerrado al terminar. */
@Composable
private fun Status(hub: Hub, device: Device?) {
    val gap by animateFloatAsState(if (device != null) 0f else OPEN, spring(0.55f, 90f), label = "cierre")
    val merge = if (hub.connecting) {
        rememberInfiniteTransition(label = "conectando")
            .animateFloat(1f, 0.72f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "gotas").value
    } else {
        animateFloatAsState(1f, label = "calma").value
    }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.size(190.dp).liquidRing(merge = { merge }, gap = { gap }), contentAlignment = Alignment.Center) {
            if (device != null) hub.vitals?.battery?.let {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("$it %", style = Type.title)
                    Text("batería", style = Type.small, color = LocalPalette.current.soft)
                }
            }
        }
        Text(
            when {
                hub.connecting -> "Conectando"
                device == null -> "Sin conexión"
                else -> hub.vitals?.model ?: "Conectado"
            },
            style = Type.title,
            align = TextAlign.Center,
        )
        Text(
            when {
                hub.connecting -> "Si el dispositivo pregunta, acepta el permiso"
                device == null -> "Elige cómo llegar al dispositivo"
                device.link == Link.Shizuku -> "Este teléfono, por Shizuku"
                device.link == Link.Root -> "Este teléfono, con root"
                device.isLocal -> "Este teléfono, por ADB inalámbrico"
                else -> "ADB en ${device.address}"
            },
            color = LocalPalette.current.soft,
            align = TextAlign.Center,
        )
    }
}

/** Memoria y almacenamiento como dos frascos medio llenos. */
@Composable
private fun Tanks(hub: Hub) {
    val vitals = hub.vitals
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Tank("Memoria", vitals?.memoryFree ?: 0, vitals?.memoryTotal ?: 0, Modifier.weight(1f))
        Tank("Almacenamiento", vitals?.storageFree ?: 0, vitals?.storageTotal ?: 0, Modifier.weight(1f))
    }
}

@Composable
private fun Tank(name: String, free: Long, total: Long, modifier: Modifier) {
    val palette = LocalPalette.current
    val used = if (total > 0) 1 - free.toFloat() / total else 0f
    val level by animateFloatAsState(used, spring(0.5f, 45f), label = "nivel")
    Box(
        modifier
            .height(132.dp)
            .glass()
            .drawBehind {
                // La ola se allana según el líquido se asienta.
                val surface = size.height * (1 - level)
                val swell = 5.dp.toPx() * (0.5f + 6 * kotlin.math.abs(used - level))
                val wave = Path().apply {
                    moveTo(0f, size.height)
                    var x = 0f
                    while (x <= size.width) {
                        lineTo(x, surface + swell * sin(x / size.width * 2 * PI.toFloat() + level * 9))
                        x += 6f
                    }
                    lineTo(size.width, size.height)
                    close()
                }
                if (total > 0) drawPath(
                    wave,
                    Brush.verticalGradient(listOf(palette.glows[0].copy(alpha = 0.62f), palette.glows[0].copy(alpha = 0.34f)), surface, size.height),
                )
            }
            .padding(18.dp),
    ) {
        Text(name, style = Type.section)
        Column(Modifier.align(Alignment.BottomStart)) {
            if (total > 0) {
                Text("${size(free)} libres", style = Type.strong)
                Text("de ${size(total)}", style = Type.small)
            }
        }
    }
}

@Composable
private fun Connected(hub: Hub, device: Device, onNetwork: () -> Unit) {
    val vitals = hub.vitals
    Group {
        if (vitals != null) {
            Item("Android ${vitals.android}", detail = if (vitals.root) "Permisos de root" else "Permisos de shell", icon = R.drawable.ic_shield_check)
        }
        Item("Explorar la red", detail = "Dispositivos, direcciones IP y servicios", icon = R.drawable.ic_radar, onClick = onNetwork)
        Item("Desconectar", icon = R.drawable.ic_unplug, onClick = hub::disconnect, trailing = {})
    }
}

private fun Context.openSafely(intent: Intent) = try {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    false
}

private fun Hub.connect(action: suspend () -> Unit) = launch("Conectando") {
    action()
    "Listo"
}

@Composable
private fun Choices(hub: Hub, onNetwork: () -> Unit) {
    val context = LocalContext.current
    val sheets = LocalSheets.current
    Group {
        Item(
            "Este teléfono con Shizuku",
            detail = when (hub.shizuku) {
                ShizukuState.Missing -> "Shizuku no está instalado"
                ShizukuState.Stopped -> "Shizuku está parado. Toca para abrirlo"
                ShizukuState.NeedsPermission -> "Falta autorizar a Celio"
                ShizukuState.Ready -> "Listo para conectar"
            },
            icon = R.drawable.ic_smartphone,
            onClick = {
                when (hub.shizuku) {
                    ShizukuState.Missing -> {
                        val store = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${ShizukuDevice.PACKAGE}"))
                        if (!context.openSafely(store)) context.openSafely(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                    }
                    ShizukuState.Stopped -> context.packageManager.getLaunchIntentForPackage(ShizukuDevice.PACKAGE)?.let(context::openSafely)
                    else -> hub.connect { hub.connectShizuku() }
                }
            },
        )
        Item(
            "Este teléfono con root",
            detail = "KernelSU, ReSukiSU, Magisk o APatch",
            icon = R.drawable.ic_shield_check,
            onClick = { hub.connect { hub.connectRoot() } },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Item("Este teléfono por ADB inalámbrico", detail = "Sin Shizuku ni ordenador", icon = R.drawable.ic_wifi, onClick = { sheets.open { SelfPairSheet() } })
        }
        Item("Otro dispositivo", detail = "Emparejar con código o escribir su IP", icon = R.drawable.ic_key_round, onClick = { sheets.open { AddressSheet(hub) } })
        Item("Explorar la red", detail = "Dispositivos, direcciones IP y servicios", icon = R.drawable.ic_radar, onClick = onNetwork)
    }
}

@Composable
private fun NearbyDevices(hub: Hub, discovery: Discovery) {
    val sheets = LocalSheets.current
    if (discovery.ready.isEmpty() && discovery.pairing.isEmpty()) return
    Group {
        Text("Cerca de ti", Modifier.padding(horizontal = 18.dp, vertical = 10.dp), style = Type.section)
        for (found in discovery.pairing) {
            Item(
                if (found.isLocal) "Este teléfono" else found.host,
                detail = "Esperando el código de emparejamiento",
                icon = R.drawable.ic_key_round,
                onClick = { sheets.open { CodeSheet(hub, found) } },
            )
        }
        for (found in discovery.ready) {
            Item(
                if (found.isLocal) "Este teléfono" else found.host,
                detail = "ADB inalámbrico activo, puerto ${found.port}",
                icon = R.drawable.ic_smartphone,
                onClick = { hub.connect { hub.connectAdb(found.host, found.port) } },
            )
        }
    }
}

@Composable
private fun SelfPairSheet() {
    val context = LocalContext.current
    val sheets = LocalSheets.current
    val begin = {
        PairingService.start(context)
        val developer = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        // Lleva directo a la opción en los Ajustes que lo entienden.
        developer.putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        if (!context.openSafely(developer)) context.openSafely(Intent(Settings.ACTION_SETTINGS))
        sheets.close()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) begin() }
    Text("Conectar este teléfono", style = Type.title)
    Text("Abre Depuración inalámbrica en Opciones de desarrollador y toca «Vincular dispositivo con código de sincronización».")
    Text("Escribe el código en la notificación de Celio, sin cerrar esa ventana. Solo hace falta la primera vez.", color = LocalPalette.current.soft)
    GlassButton(
        "Abrir ajustes",
        { if (Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else begin() },
        Modifier.fillMaxWidth(),
        primary = true,
    )
}

private val digits = KeyboardOptions(keyboardType = KeyboardType.Number)

private fun address(text: String, fallback: Int?): Pair<String, Int>? {
    val host = text.trim().substringBeforeLast(':')
    val port = if (':' in text) text.trim().substringAfterLast(':').toIntOrNull() else fallback
    return if (host.isBlank() || port == null || port !in 1..65535) null else host to port
}

@Composable
fun AddressSheet(hub: Hub, start: String = hub.lastAddress.orEmpty()) {
    val sheets = LocalSheets.current
    var pairing by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf(start) }
    var code by remember { mutableStateOf("") }
    val parsed = address(target, if (pairing) null else 5555)

    Text("Otro dispositivo", style = Type.title)
    Segments(listOf(false, true), pairing, { if (it) "Emparejar" else "Conectar" }) {
        pairing = it
        target = if (it) "" else start
    }
    Text(
        if (pairing) "En el otro dispositivo, Depuración inalámbrica muestra una IP, un puerto y un código."
        else "Usa la IP y el puerto de Depuración inalámbrica. Si el dispositivo es nuevo, emparéjalo antes.",
        color = LocalPalette.current.soft,
    )
    Field(target, { target = it }, "192.168.1.20:5555", icon = R.drawable.ic_wifi, keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri))
    if (pairing) Field(code, { code = it.filter(Char::isDigit).take(6) }, "Código de seis cifras", icon = R.drawable.ic_key_round, keyboard = digits)
    GlassButton(
        if (pairing) "Emparejar" else "Conectar",
        {
            val (host, port) = parsed!!
            if (pairing) hub.launch("Emparejando") {
                hub.pair(host, port, code)
                pairing = false
                code = ""
                target = "$host:"
                "Emparejado. Escribe ahora el puerto de conexión"
            } else {
                sheets.close()
                hub.connect { hub.connectAdb(host, port) }
            }
        },
        Modifier.fillMaxWidth(),
        primary = true,
        enabled = parsed != null && (!pairing || code.length == 6),
    )
}

@Composable
private fun CodeSheet(hub: Hub, found: Nearby) {
    val sheets = LocalSheets.current
    var code by remember { mutableStateOf("") }
    Text("Emparejar con ${found.host}", style = Type.title)
    Text("Escribe el código que aparece en su pantalla.", color = LocalPalette.current.soft)
    Field(code, { code = it.filter(Char::isDigit).take(6) }, "Código de seis cifras", icon = R.drawable.ic_key_round, keyboard = digits)
    GlassButton(
        "Emparejar",
        {
            sheets.close()
            hub.launch("Emparejando") {
                hub.pair(found.host, found.port, code)
                "Emparejado. Ya puedes tocarlo en «Cerca de ti»"
            }
        },
        Modifier.fillMaxWidth(),
        primary = true,
        enabled = code.length == 6,
    )
}

@Composable
private fun LookSheet(look: Look, onReplayIntro: () -> Unit) {
    val palette = LocalPalette.current
    val sheets = LocalSheets.current
    Text("Aspecto", style = Type.title)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for (tone in Tone.entries) {
            val sample = if (palette.dark) tone.dark else tone.light
            Column(
                Modifier.press { look.choose(tone) }.padding(4.dp).semantics { contentDescription = "Tema ${tone.label}" },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .size(60.dp)
                        .border(2.5.dp, if (look.tone == tone) palette.accent else palette.accent.copy(alpha = 0f), Round)
                        .padding(5.dp)
                        .clip(Round)
                        .drawBehind {
                            drawRect(Brush.verticalGradient(listOf(sample.top, sample.bottom)))
                            drawCircle(Brush.radialGradient(listOf(sample.glows[0], sample.glows[0].copy(alpha = 0f)), Offset(size.width, 0f), size.width))
                            drawCircle(Brush.radialGradient(listOf(sample.glows[2], sample.glows[2].copy(alpha = 0f)), Offset(0f, size.height), size.width * 0.8f))
                        },
                )
                Text(tone.label, style = Type.small)
            }
        }
    }
    Segments(Mode.entries, look.mode, { it.label }) { look.choose(it) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text("Vidrio sencillo")
            Text("Quita la refracción. Va mejor en móviles modestos", style = Type.small, color = palette.soft)
        }
        LiquidToggle({ look.simpleGlass }, look::simplify, emptyBackdrop())
    }
    GlassButton("Ver la entrada otra vez", { sheets.close(); onReplayIntro() }, Modifier.fillMaxWidth(), icon = R.drawable.ic_play)
    VersionRow()
}
