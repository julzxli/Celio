package app.celio.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.EaseInOutCubic
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.launch

private const val LENGTH = 2600
private val Gather = CubicBezierEasing(0.3f, 0f, 0.1f, 1f)

/**
 * Entrada: cinco gotas caen en espiral, se funden en un anillo abierto y ese anillo
 * resulta ser la C de Celio. Dura 2,6 s y se salta con un toque. Si el sistema tiene
 * las animaciones apagadas, termina al instante.
 */
@Composable
fun Intro(onDone: () -> Unit) {
    val palette = LocalPalette.current
    val clock = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer()
    val style = Type.display.copy(fontSize = 66.sp, lineHeight = 72.sp, letterSpacing = 0.sp, color = palette.ink)
    val letters = remember(style) { "elio".map { measurer.measure(it.toString(), style) } }
    val density = LocalDensity.current

    LaunchedEffect(Unit) {
        clock.animateTo(1f, tween(LENGTH, easing = LinearEasing))
        onDone()
    }

    fun phase(from: Int, to: Int, easing: Easing): Float =
        easing.transform(((clock.value * LENGTH - from) / (to - from)).coerceIn(0f, 1f))

    val word = with(density) { letters.sumOf { it.size.width } + 7.dp.toPx() }
    val geometry = { size: Size ->
        with(density) {
            val settle = phase(1100, 1750, EaseInOutCubic)
            val radius = lerp(66.dp.toPx(), 19.5.dp.toPx() * fontScale, settle)
            val thickness = lerp(17.dp.toPx(), 4.6.dp.toPx() * fontScale, settle)
            val mark = 2 * (19.5.dp.toPx() + 4.6.dp.toPx()) * fontScale
            val x = lerp(size.width / 2, (size.width - mark - word) / 2 + mark / 2, settle)
            RingGeometry(Offset(x, size.height / 2), radius, thickness)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .clearAndSetSemantics { contentDescription = "Celio" }
            .pointerInput(Unit) { detectTapGestures { scope.launch { clock.snapTo(1f); onDone() } } }
            .graphicsLayer {
                val leave = phase(2150, LENGTH, EaseInOutCubic)
                alpha = 1 - leave
                scaleX = 1 + leave * 0.12f
                scaleY = scaleX
            }
            .drawBehind { drawSky(palette, 0f) }
            .liquidRing(merge = { phase(0, 1250, Gather) }, geometry = geometry)
            .drawBehind {
                val ring = geometry(size)
                val mark = 2 * (19.5.dp.toPx() + 4.6.dp.toPx()) * fontScale
                var x = (size.width - mark - word) / 2 + mark + 7.dp.toPx()
                letters.forEachIndexed { i, letter ->
                    val shown = phase(1420 + i * 75, 1820 + i * 75, EaseOutCubic)
                    // La línea base se alinea con el borde inferior de la C.
                    val y = ring.center.y + (19.5.dp.toPx() + 4.6.dp.toPx()) * fontScale - letter.firstBaseline
                    if (shown > 0) drawText(letter, topLeft = Offset(x - (1 - shown) * 26.dp.toPx(), y), alpha = shown)
                    x += letter.size.width
                }
            },
    )
}
