package app.celio.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Media abertura de la C, en radianes. */
const val OPEN = 0.72f

class RingGeometry(val center: Offset, val radius: Float, val thickness: Float)

private val fitted = { size: Size -> RingGeometry(Offset(size.width / 2, size.height / 2), size.minDimension * 0.33f, size.minDimension * 0.095f) }

/**
 * La seña de Celio: un tubo de vidrio líquido. Abierto es la C del nombre; al
 * conectar un dispositivo se cierra. Con [merge] por debajo de 1 son gotas sueltas
 * que aún no se han juntado.
 */
@Composable
fun Modifier.liquidRing(
    merge: () -> Float = { 1f },
    gap: () -> Float = { OPEN },
    geometry: (Size) -> RingGeometry = fitted,
): Modifier {
    val palette = LocalPalette.current
    val low = lerp(palette.glows[0], if (palette.dark) palette.bottom else palette.accent, 0.55f)
    val middle = palette.glows[0]
    val high = Color(0xFFFFF4F8)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shader = remember { RuntimeShader(RING) }
        drawBehind { drawLiquid(shader, geometry(size), merge(), gap(), low, middle, high) }
    } else {
        drawBehind { drawPlain(geometry(size), merge(), gap(), low, middle, high) }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun DrawScope.drawLiquid(shader: RuntimeShader, ring: RingGeometry, merge: Float, gap: Float, low: Color, middle: Color, high: Color) {
    shader.setFloatUniform("c", ring.center.x, ring.center.y)
    shader.setFloatUniform("r", ring.radius)
    shader.setFloatUniform("th", ring.thickness)
    shader.setFloatUniform("gap", gap.coerceAtLeast(0f))
    shader.setFloatUniform("m", merge)
    shader.setColorUniform("low", low.toArgb())
    shader.setColorUniform("mid", middle.toArgb())
    shader.setColorUniform("high", high.toArgb())
    drawRect(ShaderBrush(shader))
}

/** Misma forma sin sombreador, para Android 12 y anteriores. */
private fun DrawScope.drawPlain(ring: RingGeometry, merge: Float, gap: Float, low: Color, middle: Color, high: Color) {
    val away = 1 - merge
    val topLeft = ring.center - Offset(ring.radius, ring.radius)
    val size = Size(ring.radius * 2, ring.radius * 2)
    val start = gap * 180 / PI.toFloat()
    val sweep = (360 - 2 * start) * ((merge - 0.4f) / 0.6f).coerceIn(0f, 1f)
    fun arc(color: Color, width: Float, shift: Float) =
        drawArc(color, start, sweep, false, topLeft + Offset(shift, shift), size, style = Stroke(width, cap = StrokeCap.Round))
    if (sweep > 0) {
        arc(low, ring.thickness * 2, 0f)
        arc(middle, ring.thickness * 1.5f, -ring.thickness * 0.14f)
        arc(high.copy(alpha = 0.8f), ring.thickness * 0.35f, -ring.thickness * 0.4f)
    }
    if (away > 0.01f) repeat(5) { i ->
        val angle = gap + 0.5f + i * (2 * PI.toFloat() - 2 * gap - 1) / 4 + away * (2.2f + i * 0.35f)
        val distance = ring.radius * (1 + away * away * (3.2f + i * 0.9f))
        val at = ring.center + Offset(cos(angle), sin(angle)) * distance
        drawCircle(middle, ring.thickness * (0.9f + away), at)
        drawCircle(high, ring.thickness * 0.3f, at - Offset(ring.thickness, ring.thickness) * 0.35f)
    }
}

private const val RING = """
uniform float2 c;
uniform float r;
uniform float th;
uniform float gap;
uniform float m;
layout(color) uniform half4 low;
layout(color) uniform half4 mid;
layout(color) uniform half4 high;

float smin(float a, float b, float k) {
    float h = max(k - abs(a - b), 0.0) / k;
    return min(a, b) - h * h * k * 0.25;
}

// Distancia a la superficie: un arco y cinco gotas que se funden con él.
float scene(float2 p) {
    float2 q = p - c;
    float e = 1.0 - m;
    float aperture = 3.14159265 - gap;
    float2 a = float2(abs(q.y), -q.x);
    float2 sc = float2(sin(aperture), cos(aperture));
    float arc = (sc.y * a.x > sc.x * a.y) ? length(a - sc * r) : abs(length(a) - r);
    float d = arc - th * smoothstep(0.35, 1.0, m) + (1.0 - smoothstep(0.3, 0.55, m)) * r;
    float k = th * (0.02 + 2.2 * e);
    for (int i = 0; i < 5; i++) {
        float f = float(i);
        float angle = gap + 0.5 + f * (6.2831853 - 2.0 * gap - 1.0) / 4.0 + e * (2.2 + f * 0.35);
        float away = r * (1.0 + e * e * (3.2 + f * 0.9));
        float2 at = away * float2(cos(angle), sin(angle));
        d = smin(d, length(q - at) - th * (0.9 + e * (1.0 + 0.4 * sin(f * 2.1))), k);
    }
    return d;
}

half4 main(float2 p) {
    float d = scene(p);
    if (d > 1.5) return half4(0.0);
    float2 g = float2(scene(p + float2(1.0, 0.0)) - d, scene(p + float2(0.0, 1.0)) - d);
    float x = clamp(-d / th, 0.0, 1.0);
    float h = sqrt(max(1.0 - (1.0 - x) * (1.0 - x), 0.0));
    float3 n = normalize(float3(g * (1.0 - x), h + 0.001));
    float lit = dot(n, normalize(float3(-0.45, -0.75, 0.6))) * 0.5 + 0.5;
    float3 color = mix(low.rgb, mid.rgb, smoothstep(0.1, 0.62, lit));
    color = mix(color, high.rgb, 0.75 * smoothstep(0.66, 1.0, lit));
    // Luz que atraviesa el tubo y sale por el lado opuesto.
    color += high.rgb * 0.45 * pow(max(dot(n, normalize(float3(0.5, 0.8, 0.4))), 0.0), 7.0);
    color += pow(max(dot(n, normalize(float3(-0.38, -0.6, 0.85))), 0.0), 60.0);
    float alpha = smoothstep(1.0, -1.0, d);
    return half4(half3(clamp(color, 0.0, 1.0) * alpha), alpha);
}
"""
