package app.celio.ui.screens

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.celio.R
import app.celio.core.Apps
import app.celio.core.Device
import app.celio.core.Hub
import app.celio.core.Notice
import app.celio.core.Speed
import app.celio.core.Tuner
import app.celio.ui.Empty
import app.celio.ui.GlassButton
import app.celio.ui.Group
import app.celio.ui.Header
import app.celio.ui.Item
import app.celio.ui.LocalHub
import app.celio.ui.LocalPalette
import app.celio.ui.LocalSheets
import app.celio.ui.Segments
import app.celio.ui.Text
import app.celio.ui.Type
import app.celio.ui.glass
import java.io.IOException
import kotlinx.coroutines.CancellationException

private fun Hub.care(title: String, work: suspend (Device, Notice) -> String) = launch(title) { notice ->
    val target = device ?: throw IOException("Conecta un dispositivo primero")
    work(target, notice).also { loadVitals() }
}

private suspend fun Hub.sleepAll(device: Device) {
    // Una app marcada puede no estar en este dispositivo.
    for (id in sleeping) runCatching { Apps.setSleeping(device, id, true) }.onFailure { if (it is CancellationException) throw it }
}

private fun Hub.freed(bytes: Long) = if (bytes > 0) "${Formatter.formatShortFileSize(context, bytes)} recuperados" else "Las cachés ya estaban vacías"

@Composable
fun CareScreen(goHome: () -> Unit) {
    val hub = LocalHub.current
    val sheets = LocalSheets.current
    val soft = LocalPalette.current.soft
    val device = hub.device
    var speed by remember(device) { mutableStateOf<Speed?>(null) }
    LaunchedEffect(device) {
        if (device != null) speed = runCatching { Tuner.speed(device) }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    Page {
        item { Header("Optimizar") }
        if (device == null) {
            item { Empty("Sin conexión", "Conecta un dispositivo para liberar memoria y espacio.", action = "Conectar", onAction = goHome) }
            return@Page
        }
        item {
            Column(Modifier.fillMaxWidth().glass().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Puesta a punto", style = Type.title)
                Text("Duerme las apps marcadas, cierra lo que quedó en segundo plano y vacía las cachés. No borra datos.", color = soft)
                GlassButton(
                    "Optimizar ahora",
                    {
                        hub.care("Optimizando") { target, notice ->
                            notice.detail = "Durmiendo apps"
                            notice.progress = 0.1f
                            hub.sleepAll(target)
                            notice.detail = "Cerrando procesos"
                            notice.progress = 0.4f
                            Tuner.closeBackground(target)
                            notice.detail = "Vaciando cachés"
                            notice.progress = 0.6f
                            hub.freed(Tuner.trimCaches(target))
                        }
                    },
                    Modifier.fillMaxWidth(),
                    icon = R.drawable.ic_sparkles,
                    primary = true,
                )
            }
        }
        item {
            Group {
                Item(
                    "Dormir apps",
                    detail = when (val count = hub.sleeping.size) {
                        0 -> "Marca apps con «Dormir» en la pestaña Apps"
                        1 -> "1 app marcada"
                        else -> "$count apps marcadas"
                    },
                    icon = R.drawable.ic_moon,
                    trailing = {},
                    onClick = {
                        if (hub.sleeping.isNotEmpty()) hub.care("Durmiendo apps") { target, _ ->
                            hub.sleepAll(target)
                            "Dormidas"
                        }
                    },
                )
                Item("Cerrar segundo plano", detail = "Libera memoria. Lo que estés usando sigue abierto", icon = R.drawable.ic_cpu, trailing = {}, onClick = {
                    hub.care("Cerrando procesos") { target, _ ->
                        Tuner.closeBackground(target)
                        "Memoria liberada"
                    }
                })
                Item("Vaciar cachés", detail = "Recupera espacio de todas las apps", icon = R.drawable.ic_hard_drive, trailing = {}, onClick = {
                    hub.care("Vaciando cachés") { target, _ -> hub.freed(Tuner.trimCaches(target)) }
                })
                Item("Acelerar apps", detail = "Las recompila según tu uso. Tarda varios minutos", icon = R.drawable.ic_zap, trailing = {}, onClick = {
                    sheets.confirm("¿Recompilar todas las apps?", "Abrirán más rápido. Puede tardar varios minutos y calentar el móvil; conviene tenerlo cargando.", "Recompilar") {
                        hub.care("Recompilando apps") { target, notice ->
                            Tuner.compile(target) { count -> if (count > 0) notice.detail = "$count hechas" }
                            "Apps recompiladas"
                        }
                    }
                })
            }
        }
        item {
            Column(Modifier.fillMaxWidth().glass().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Animaciones del sistema", style = Type.section)
                Segments(Speed.entries, speed, { it.label }) { chosen ->
                    hub.care("Cambiando animaciones") { target, _ ->
                        Tuner.setSpeed(target, chosen)
                        speed = chosen
                        "Hecho"
                    }
                }
            }
        }
    }
}
