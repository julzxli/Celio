package app.celio.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.celio.R
import app.celio.core.Device
import app.celio.core.Hub
import app.celio.core.quote
import app.celio.ui.BarSpace
import app.celio.ui.Empty
import app.celio.ui.Field
import app.celio.ui.GlassButton
import app.celio.ui.Header
import app.celio.ui.LocalHub
import app.celio.ui.LocalPalette
import app.celio.ui.RoundButton
import app.celio.ui.Text
import app.celio.ui.Type
import app.celio.ui.glass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class Kind { Command, Out, Error }

class Line(val text: String, val kind: Kind)

class TerminalState {
    val lines = mutableStateListOf<Line>()
    val scroll = LazyListState()
    var input by mutableStateOf("")
    var folder by mutableStateOf("/")
    var job by mutableStateOf<Job?>(null)

    private fun add(text: String, kind: Kind) {
        if (lines.size >= LIMIT) lines.removeRange(0, LIMIT / 4)
        lines += Line(text, kind)
    }

    fun run(hub: Hub, device: Device, command: String) {
        if (command.isBlank() || job != null) return
        add("$ ${command.trim()}", Kind.Command)
        input = ""
        val pending = StringBuilder()
        // Cada orden es un proceso nuevo: al final se anota la carpeta para seguir en ella.
        val script = "cd ${quote(folder)} 2>/dev/null\n$command\n__r=\$?; printf '\\001%s\\n' \"\$PWD\"; exit \$__r"

        fun receive(text: String, kind: Kind) {
            pending.append(text)
            while (true) {
                val end = pending.indexOf("\n")
                if (end < 0) break
                val line = pending.substring(0, end).trimEnd('\r')
                pending.delete(0, end + 1)
                val mark = line.indexOf(MARK)
                if (mark < 0) {
                    add(line, kind)
                } else {
                    if (mark > 0) add(line.substring(0, mark), kind)
                    folder = line.substring(mark + 1).ifEmpty { "/" }
                }
            }
        }
        job = hub.scope.launch {
            try {
                val code = device.stream(script) { channel, data ->
                    val text = String(data)
                    // Llega por el hilo de red; la lista solo se toca en el principal.
                    hub.scope.launch(kotlinx.coroutines.Dispatchers.Main) { receive(text, if (channel == 2) Kind.Error else Kind.Out) }
                }
                kotlinx.coroutines.yield()
                if (pending.isNotEmpty()) add(pending.toString(), Kind.Out)
                if (code != 0) add("Terminó con código $code", Kind.Error)
            } catch (e: CancellationException) {
                add("Parado", Kind.Error)
                throw e
            } catch (e: Exception) {
                add(e.message ?: "Algo falló", Kind.Error)
            } finally {
                job = null
            }
        }
    }

    private companion object {
        const val LIMIT = 4000
        const val MARK = '\u0001'
    }
}

private val examples = listOf(
    "pm list packages -3", "dumpsys battery", "df -h", "top -n 1 -m 10", "getprop ro.build.version.release", "settings list global", "ip addr", "logcat -d -t 80",
)

@Composable
fun TerminalScreen(state: TerminalState, goHome: () -> Unit) {
    val hub = LocalHub.current
    val palette = LocalPalette.current
    val device = hub.device
    // Con el teclado abierto, la barra flotante queda debajo y no hay que dejarle sitio.
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(state.lines.size) { if (state.lines.isNotEmpty()) state.scroll.scrollToItem(state.lines.size - 1) }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 18.dp).padding(top = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Header("Terminal") {
            if (state.lines.isNotEmpty()) RoundButton(R.drawable.ic_eraser, "Limpiar", { state.lines.clear() })
        }
        if (device == null) {
            Empty("Sin conexión", "Conecta un dispositivo para enviarle órdenes de shell.", action = "Conectar", onAction = goHome)
            return@Column
        }
        SelectionContainer(Modifier.weight(1f).fillMaxWidth().glass()) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state.scroll, contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 14.dp)) {
                if (state.lines.isEmpty()) item {
                    Text("Las órdenes se ejecutan con los permisos de shell. Prueba una de abajo.", color = palette.soft)
                }
                items(state.lines) { line ->
                    Text(
                        line.text,
                        Modifier.padding(top = if (line.kind == Kind.Command) 8.dp else 0.dp),
                        style = Type.mono,
                        color = when (line.kind) {
                            Kind.Command -> palette.accent
                            Kind.Out -> palette.ink
                            Kind.Error -> palette.soft
                        },
                    )
                }
            }
        }
        if (state.input.isEmpty() && state.job == null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (example in examples) GlassButton(example, { state.run(hub, device, example) })
        }
        Row(
            Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)).padding(bottom = if (typing) 12.dp else BarSpace - 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Field(
                state.input,
                { state.input = it },
                state.folder,
                Modifier.weight(1f),
                icon = R.drawable.ic_chevron_right,
                style = Type.mono,
                keyboard = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Send),
                actions = KeyboardActions(onSend = { state.run(hub, device, state.input) }),
            )
            if (state.job != null) RoundButton(R.drawable.ic_square, "Parar", { state.job?.cancel() })
            else RoundButton(R.drawable.ic_play, "Ejecutar", { state.run(hub, device, state.input) })
        }
    }
}
