package app.celio.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import app.celio.R
import app.celio.core.HostKind
import app.celio.core.NetHost
import app.celio.core.NetScan
import app.celio.core.Subnet
import app.celio.ui.Empty
import app.celio.ui.GlassButton
import app.celio.ui.Header
import app.celio.ui.Item
import app.celio.ui.LocalHub
import app.celio.ui.LocalPalette
import app.celio.ui.LocalSheets
import app.celio.ui.RoundButton
import app.celio.ui.Text
import app.celio.ui.Type
import app.celio.ui.glass
import app.celio.ui.liquidRing
import kotlinx.coroutines.CancellationException

private val icons = mapOf(
    HostKind.Self to R.drawable.ic_smartphone,
    HostKind.Router to R.drawable.ic_router,
    HostKind.Android to R.drawable.ic_smartphone,
    HostKind.Apple to R.drawable.ic_smartphone,
    HostKind.Computer to R.drawable.ic_monitor,
    HostKind.Printer to R.drawable.ic_printer,
    HostKind.Tv to R.drawable.ic_tv,
    HostKind.Server to R.drawable.ic_server,
    HostKind.Unknown to R.drawable.ic_wifi,
)

@Composable
fun NetworkScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    var round by remember { mutableIntStateOf(0) }
    var hosts by remember { mutableStateOf<List<NetHost>>(emptyList()) }
    var subnet by remember { mutableStateOf<Subnet?>(null) }
    var busy by remember { mutableStateOf(true) }

    LaunchedEffect(round) {
        busy = true
        subnet = NetScan.subnet(context)
        try {
            hosts = subnet?.let { NetScan.scan(it, hub.device) }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            hub.show("No se pudo explorar la red", e.message, app.celio.core.Notice.State.Failed)
        }
        busy = false
    }

    Page(spacing = 10.dp) {
        item {
            Header("Red") {
                RoundButton(R.drawable.ic_refresh_cw, "Repetir", { round++ }, enabled = !busy)
                RoundButton(R.drawable.ic_x, "Volver", onBack)
            }
        }
        when {
            busy -> item {
                val merge by rememberInfiniteTransition(label = "búsqueda")
                    .animateFloat(0.62f, 0.9f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "gotas")
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(200.dp).liquidRing(merge = { merge }))
                    Text("Buscando dispositivos", style = Type.title)
                    subnet?.let { Text(it.toString(), color = LocalPalette.current.soft) }
                }
            }
            subnet == null -> item { Empty("Sin red local", "Conéctate a una wifi para ver quién más hay en ella.", action = "Repetir", onAction = { round++ }) }
            else -> {
                item {
                    Text(
                        "${hosts.size} ${if (hosts.size == 1) "dispositivo" else "dispositivos"} en ${subnet}",
                        Modifier.padding(start = 6.dp, bottom = 4.dp),
                        color = LocalPalette.current.soft,
                    )
                }
                items(hosts, key = { it.ip }) { host ->
                    Item(
                        host.name ?: host.kind.label,
                        Modifier.glass(),
                        detail = buildString {
                            append(host.ip)
                            if (host.name != null && host.kind != HostKind.Unknown) append(", ${host.kind.label.lowercase()}")
                        },
                        icon = icons.getValue(host.kind),
                        onClick = { sheets.open { HostSheet(host) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun HostSheet(host: NetHost) {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val soft = LocalPalette.current.soft
    Text(host.name ?: host.kind.label, style = Type.title)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(host.ip)
        host.mac?.let { Text("MAC $it") }
        Text("Responde en ${host.millis} ms", color = soft)
    }
    if (host.ports.isEmpty()) {
        Text("No tiene abierto ninguno de los servicios habituales.", color = soft)
    } else {
        Text("Servicios abiertos", style = Type.section)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (port in host.ports) Text("$port  ${NetScan.services[port].orEmpty()}")
        }
    }
    if (host.kind != HostKind.Self) {
        val open = 5555 in host.ports
        GlassButton(
            if (open) "Conectar por ADB" else "Emparejar o conectar",
            {
                if (open) {
                    sheets.close()
                    hub.launch("Conectando") {
                        hub.connectAdb(host.ip, 5555)
                        "Listo"
                    }
                } else {
                    sheets.open { AddressSheet(hub, "${host.ip}:") }
                }
            },
            Modifier.fillMaxWidth(),
            primary = open,
        )
    }
    GlassButton("Copiar IP", { clipboard.setText(AnnotatedString(host.ip)); sheets.close() }, Modifier.fillMaxWidth(), icon = R.drawable.ic_copy)
}
