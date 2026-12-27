package app.celio.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import app.celio.R
import app.celio.core.Hub
import app.celio.core.Notice
import app.celio.ui.liquid.LiquidBottomTab
import app.celio.ui.liquid.LiquidBottomTabs
import app.celio.ui.screens.AppsScreen
import app.celio.ui.screens.AppsState
import app.celio.ui.screens.CareScreen
import app.celio.ui.screens.FilesScreen
import app.celio.ui.screens.FilesState
import app.celio.ui.screens.HomeScreen
import app.celio.ui.screens.InstallSheet
import app.celio.ui.screens.TerminalScreen
import app.celio.ui.screens.TerminalState
import app.celio.ui.screens.UpdateWatcher
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

private enum class Tab(val label: String, @DrawableRes val icon: Int) {
    Home("Inicio", R.drawable.ic_house),
    Apps("Apps", R.drawable.ic_layout_grid),
    Files("Archivos", R.drawable.ic_folder),
    Care("Optimizar", R.drawable.ic_gauge),
    Terminal("Terminal", R.drawable.ic_terminal),
}

/** Hoja inferior. Solo hay una a la vez. */
class Sheets {
    var current by mutableStateOf<(@Composable ColumnScope.() -> Unit)?>(null)
        private set

    fun open(content: @Composable ColumnScope.() -> Unit) {
        current = content
    }

    fun close() {
        current = null
    }

    fun confirm(title: String, text: String, action: String, onConfirm: () -> Unit) = open {
        Text(title, style = Type.title)
        Text(text, color = LocalPalette.current.soft)
        GlassButton(action, { close(); onConfirm() }, Modifier.fillMaxWidth(), primary = true)
        GlassButton("Cancelar", ::close, Modifier.fillMaxWidth())
    }
}

val LocalSheets = staticCompositionLocalOf<Sheets> { error("Sin hojas") }
val LocalHub = staticCompositionLocalOf<Hub> { error("Sin Hub") }

/** Espacio que tapa la barra flotante. */
val BarSpace = 104.dp

@Composable
fun CelioRoot(hub: Hub, playIntro: Boolean) {
    val look = remember { Look(hub.context) }
    val dark = when (look.mode) {
        Mode.System -> isSystemInDarkTheme()
        Mode.Light -> false
        Mode.Dark -> true
    }
    val palette = if (dark) look.tone.dark else look.tone.light
    val sheets = remember { Sheets() }
    var intro by remember { mutableStateOf(playIntro) }
    var tab by rememberSaveable { mutableIntStateOf(0) }

    val view = LocalView.current
    SideEffect {
        val window = (view.context as Activity).window
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    CompositionLocalProvider(
        LocalPalette provides palette,
        LocalSimpleGlass provides look.simpleGlass,
        LocalHub provides hub,
        LocalSheets provides sheets,
    ) {
        val sky = rememberLayerBackdrop()
        val content = rememberLayerBackdrop()
        // La luz del fondo se desplaza al cambiar de pestaña, y el vidrio la sigue.
        val drift by animateFloatAsState(tab / 4f, spring(dampingRatio = 0.8f, stiffness = 60f), label = "luz")

        val apps = remember(hub.device) { AppsState() }
        val files = remember(hub.device) { FilesState() }
        val terminal = remember(hub.device) { TerminalState() }

        LaunchedEffect(hub.incoming) {
            if (hub.incoming.isNotEmpty()) sheets.open { InstallSheet() }
        }
        UpdateWatcher(ready = !intro)
        BackHandler(tab != 0 && sheets.current == null) { tab = 0 }

        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().layerBackdrop(content)) {
                Box(Modifier.fillMaxSize().layerBackdrop(sky).drawBehind { drawSky(palette, drift) })
                CompositionLocalProvider(LocalBackdrop provides sky) {
                    AnimatedContent(
                        tab,
                        Modifier.fillMaxSize(),
                        transitionSpec = {
                            (fadeIn(tween(220, 60)) + scaleIn(spring(0.8f, 380f), 0.97f)) togetherWith fadeOut(tween(110))
                        },
                        label = "pestaña",
                    ) { shown ->
                        when (Tab.entries[shown]) {
                            Tab.Home -> HomeScreen(look, onReplayIntro = { intro = true })
                            Tab.Apps -> AppsScreen(apps, goHome = { tab = 0 })
                            Tab.Files -> FilesScreen(files, goHome = { tab = 0 })
                            Tab.Care -> CareScreen(goHome = { tab = 0 })
                            Tab.Terminal -> TerminalScreen(terminal, goHome = { tab = 0 })
                        }
                    }
                }
            }

            CompositionLocalProvider(LocalBackdrop provides content) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .widthIn(max = 480.dp),
                ) {
                    LiquidBottomTabs(
                        selectedTabIndex = { tab },
                        onTabSelected = { tab = it },
                        backdrop = content,
                        tabsCount = Tab.entries.size,
                    ) {
                        Tab.entries.forEachIndexed { i, item ->
                            LiquidBottomTab({ tab = i }) {
                                Icon(item.icon, size = 21.dp)
                                Text(item.label, style = Type.tab, maxLines = 1)
                            }
                        }
                    }
                }
                Sheet(sheets)
                Island(hub)
            }

            AnimatedVisibility(intro, enter = fadeIn(tween(200)), exit = fadeOut(tween(1))) { Intro { intro = false } }
        }
    }
}

/** Degradado con tres focos de color. Sin movimiento propio: animarlo siempre gastaría batería. */
fun DrawScope.drawSky(palette: Palette, drift: Float) {
    drawRect(Brush.verticalGradient(listOf(palette.top, palette.bottom)))
    val spots = listOf(
        Triple(0.92f - drift * 0.75f, 0.10f + drift * 0.08f, 0.75f),
        Triple(0.02f + drift * 0.55f, 0.48f - drift * 0.10f, 0.70f),
        Triple(0.85f - drift * 0.30f, 0.88f, 0.85f),
    )
    spots.forEachIndexed { i, (x, y, radius) ->
        val center = Offset(size.width * x, size.height * y)
        val reach = size.width * radius
        val color = palette.glows[i]
        drawCircle(
            Brush.radialGradient(listOf(color.copy(alpha = 0.72f), color.copy(alpha = 0.28f), color.copy(alpha = 0f)), center, reach),
            reach,
            center,
        )
    }
}

@Composable
private fun BoxScope.Sheet(sheets: Sheets) {
    val palette = LocalPalette.current
    // Se conserva el último contenido para poder animar la salida.
    var last by remember { mutableStateOf<(@Composable ColumnScope.() -> Unit)?>(null) }
    val open = sheets.current != null
    LaunchedEffect(sheets.current) { sheets.current?.let { last = it } }
    BackHandler(open) { sheets.close() }

    AnimatedVisibility(open, enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF2B0A19).copy(alpha = 0.28f))
                .pointerInput(Unit) { detectTapGestures { sheets.close() } },
        )
    }
    AnimatedVisibility(
        open,
        Modifier.align(Alignment.BottomCenter),
        enter = slideInVertically(spring(0.78f, 420f)) { it } + fadeIn(),
        exit = slideOutVertically(spring(1f, 600f)) { it } + fadeOut(),
    ) {
        val shown = sheets.current ?: last ?: return@AnimatedVisibility
        Column(
            Modifier
                .imePadding()
                .navigationBarsPadding()
                .padding(10.dp)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .glass(
                    androidx.compose.foundation.shape.RoundedCornerShape(36.dp),
                    tint = palette.solid.copy(alpha = 0.72f),
                    blur = 18.dp,
                    depth = 26.dp,
                    floating = true,
                )
                .pointerInput(Unit) { detectTapGestures { } }
                .animateContentSize(spring(0.85f, 500f))
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            CompositionLocalProvider(LocalBackdrop provides null) { shown() }
        }
    }
}

/** Avisos y avance, en una sola pieza bajo la barra de estado. */
@Composable
private fun BoxScope.Island(hub: Hub) {
    val palette = LocalPalette.current
    val notice = hub.notice
    var last by remember { mutableStateOf<Notice?>(null) }
    LaunchedEffect(notice) { if (notice != null) last = notice }

    AnimatedVisibility(
        notice != null,
        Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
        enter = scaleIn(spring(0.62f, 380f), 0.4f) + fadeIn(),
        exit = scaleOut(tween(180), 0.6f) + fadeOut(tween(160)),
    ) {
        val shown = notice ?: last ?: return@AnimatedVisibility
        val running = shown.state == Notice.State.Running
        Row(
            Modifier
                .widthIn(max = 460.dp)
                .press(onClick = hub::dismiss)
                .glass(androidx.compose.foundation.shape.RoundedCornerShape(26.dp), tint = palette.solid.copy(alpha = 0.74f), blur = 14.dp, depth = 16.dp, floating = true)
                .animateContentSize(spring(0.7f, 450f))
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = 16.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (shown.state) {
                Notice.State.Running -> {
                    // El anillo se cierra a medida que avanza el trabajo.
                    val closed by animateFloatAsState(shown.progress ?: 0.35f, label = "avance")
                    Box(Modifier.size(30.dp).liquidRing(gap = { 2.6f * (1 - closed) }))
                }
                Notice.State.Done -> Icon(R.drawable.ic_check, tint = palette.accent)
                Notice.State.Failed -> Icon(R.drawable.ic_x, tint = palette.accent)
            }
            Column(Modifier.weight(1f, fill = false)) {
                Text(shown.title, style = Type.strong, maxLines = 1)
                val detail = shown.detail ?: shown.progress?.let { "${(it * 100).toInt()} %" }
                if (detail != null) Text(detail, style = Type.small, color = palette.soft, maxLines = 4)
            }
            if (running) {
                Box(Modifier.press(onClick = hub::cancelRunning).clip(Round).background(palette.fill).padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Text("Parar", style = Type.small)
                }
            }
        }
    }
}

/** Título grande y acciones, igual en todas las pantallas. */
@Composable
fun Header(title: String, modifier: Modifier = Modifier, actions: @Composable () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().height(56.dp).padding(start = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = Type.display, maxLines = 1)
        actions()
    }
}

@Composable
fun Empty(title: String, text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(110.dp).liquidRing())
        Text(title, style = Type.title, align = TextAlign.Center)
        Text(text, color = LocalPalette.current.soft, align = TextAlign.Center)
        if (action != null) GlassButton(action, onAction, Modifier.padding(top = 8.dp), primary = true)
    }
}
