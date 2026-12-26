package app.celio.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import app.celio.R

class Palette(
    val dark: Boolean,
    /** Fondo, de arriba abajo. */
    val top: Color,
    val bottom: Color,
    /** Manchas de luz que el vidrio refracta. */
    val glows: List<Color>,
    val accent: Color,
    val onAccent: Color,
    val ink: Color,
    val soft: Color,
) {
    /** Tinte del vidrio. */
    val glass = if (dark) Color(0xFF3A1024).copy(alpha = 0.42f) else Color.White.copy(alpha = 0.42f)

    /** Sustituto opaco cuando no hay desenfoque detrás. */
    val solid = if (dark) Color(0xFF431A2D) else Color(0xFFFFF1F6)

    /** Relleno dentro de una pieza de vidrio. */
    val fill = ink.copy(alpha = if (dark) 0.10f else 0.07f)
}

enum class Tone(val label: String, val light: Palette, val dark: Palette) {
    Petal(
        "Pétalo",
        light(0xFFFFE6EE, 0xFFFFC4D8, listOf(0xFFFF86B0, 0xFFFFB39E, 0xFFE59BEF), 0xFFC71F63),
        dark(0xFF2B0A19, 0xFF4E1230, listOf(0xFFB3225F, 0xFF8A2A5E, 0xFF6E2B86), 0xFFFF8DB6),
    ),
    Raspberry(
        "Frambuesa",
        light(0xFFFFD6E3, 0xFFFF9CBF, listOf(0xFFF2387F, 0xFFFF7A93, 0xFFFF9BD0), 0xFFA80D4B),
        dark(0xFF250512, 0xFF5C0B30, listOf(0xFFD0175F, 0xFF97123F, 0xFF7C1550), 0xFFFF75A6),
    ),
    Peach(
        "Melocotón",
        light(0xFFFFEDE4, 0xFFFFC9BD, listOf(0xFFFF9A8A, 0xFFFFC48C, 0xFFFF8FAF), 0xFFBF2C44),
        dark(0xFF2A0D0C, 0xFF572019, listOf(0xFFC4473F, 0xFFA65A2E, 0xFFA02C55), 0xFFFF9E94),
    ),
    Orchid(
        "Orquídea",
        light(0xFFFAE5FB, 0xFFE6BDF1, listOf(0xFFD67BE8, 0xFFFF92C6, 0xFFA99BFF), 0xFF9A239F),
        dark(0xFF1F0A26, 0xFF45164F, listOf(0xFF8E2FA3, 0xFFB02A78, 0xFF5140A6), 0xFFF09BF0),
    ),
}

private fun light(top: Long, bottom: Long, glows: List<Long>, accent: Long) = Palette(
    dark = false, Color(top), Color(bottom), glows.map(::Color), Color(accent),
    onAccent = Color.White, ink = Color(0xFF43102A), soft = Color(0xFF7E3F5B),
)

private fun dark(top: Long, bottom: Long, glows: List<Long>, accent: Long) = Palette(
    dark = true, Color(top), Color(bottom), glows.map(::Color), Color(accent),
    onAccent = Color(0xFF3B0820), ink = Color(0xFFFFEAF1), soft = Color(0xFFE3AFC4),
)

enum class Mode(val label: String) { System("Sistema"), Light("Claro"), Dark("Oscuro") }

/** Aspecto elegido por la persona. */
class Look(context: Context) {
    private val prefs = context.getSharedPreferences("look", Context.MODE_PRIVATE)

    var tone by mutableStateOf(Tone.entries.firstOrNull { it.name == prefs.getString("tone", null) } ?: Tone.Petal)
        private set
    var mode by mutableStateOf(Mode.entries.firstOrNull { it.name == prefs.getString("mode", null) } ?: Mode.System)
        private set
    var simpleGlass by mutableStateOf(prefs.getBoolean("simple", false))
        private set

    fun choose(tone: Tone) {
        this.tone = tone
        prefs.edit { putString("tone", tone.name) }
    }

    fun choose(mode: Mode) {
        this.mode = mode
        prefs.edit { putString("mode", mode.name) }
    }

    fun simplify(value: Boolean) {
        simpleGlass = value
        prefs.edit { putBoolean("simple", value) }
    }
}

val LocalPalette = staticCompositionLocalOf<Palette> { error("Sin paleta") }

@OptIn(ExperimentalTextApi::class)
private fun variable(resource: Int, vararg weights: Int) = FontFamily(
    weights.map { Font(resource, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) },
)

val Outfit = variable(R.font.outfit, 500, 600)
val Figtree = variable(R.font.figtree, 400, 500, 600)

object Type {
    val display = TextStyle(fontFamily = Outfit, fontWeight = FontWeight(600), fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.6).sp)
    val title = TextStyle(fontFamily = Outfit, fontWeight = FontWeight(600), fontSize = 22.sp, lineHeight = 28.sp, letterSpacing = (-0.2).sp)
    val section = TextStyle(fontFamily = Outfit, fontWeight = FontWeight(500), fontSize = 17.sp, lineHeight = 22.sp)
    val body = TextStyle(fontFamily = Figtree, fontWeight = FontWeight(500), fontSize = 16.sp, lineHeight = 22.sp)
    val strong = TextStyle(fontFamily = Figtree, fontWeight = FontWeight(600), fontSize = 16.sp, lineHeight = 22.sp)
    val small = TextStyle(fontFamily = Figtree, fontWeight = FontWeight(400), fontSize = 13.5.sp, lineHeight = 19.sp)
    val tab = TextStyle(fontFamily = Figtree, fontWeight = FontWeight(600), fontSize = 11.sp, lineHeight = 13.sp)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 18.sp)
}
