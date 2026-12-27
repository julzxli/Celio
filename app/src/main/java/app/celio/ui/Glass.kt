package app.celio.ui

import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.shadow.Shadow

/** Lo que hay detrás del vidrio. Nulo dentro de otra pieza: vidrio sobre vidrio no se lee. */
val LocalBackdrop = staticCompositionLocalOf<Backdrop?> { null }
val LocalSimpleGlass = staticCompositionLocalOf { false }

val Round = RoundedCornerShape(50)
val Card = RoundedCornerShape(28.dp)

/**
 * Superficie de vidrio líquido. Con [floating] flota sobre contenido, así que sin
 * desenfoque (Android 11 o anterior, o vidrio sencillo) pasa a ser opaca.
 */
@Composable
fun Modifier.glass(
    shape: CornerBasedShape = Card,
    tint: Color = LocalPalette.current.glass,
    blur: Dp = 10.dp,
    depth: Dp = 18.dp,
    floating: Boolean = false,
    backdrop: Backdrop? = LocalBackdrop.current,
): Modifier {
    val palette = LocalPalette.current
    val flat = LocalSimpleGlass.current || Build.VERSION.SDK_INT < Build.VERSION_CODES.S
    if (backdrop == null) return clip(shape).background(if (tint == palette.glass) palette.fill else tint)
    if (flat) return clip(shape).background(if (!floating) tint else if (tint == palette.glass) palette.solid else tint.copy(alpha = 1f))
    val shade = Shadow(radius = 18.dp, color = Color(0xFF7A0F3D).copy(alpha = if (palette.dark) 0.35f else 0.13f))
    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            vibrancy()
            blur(blur.toPx())
            lens(depth.toPx(), depth.toPx() * 1.4f)
        },
        shadow = { shade },
        onDrawSurface = { drawRect(tint) },
    )
}

/** Pulsación elástica: la pieza cede un poco y vuelve. */
@Composable
fun Modifier.press(
    enabled: Boolean = true,
    role: Role? = Role.Button,
    label: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(dampingRatio = 0.45f, stiffness = 500f), label = "pulsación")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.combinedClickable(interaction, indication = null, enabled = enabled, role = role, onClickLabel = label, onLongClick = onLongClick, onClick = onClick)
}

@Composable
fun Text(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = Type.body,
    color: Color = LocalPalette.current.ink,
    maxLines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Start,
) = BasicText(
    text,
    modifier,
    style.copy(color = color, textAlign = align),
    overflow = TextOverflow.Ellipsis,
    maxLines = maxLines,
)

@Composable
fun Icon(@DrawableRes id: Int, modifier: Modifier = Modifier, tint: Color = LocalPalette.current.ink, size: Dp = 22.dp) =
    Image(painterResource(id), contentDescription = null, modifier = modifier.size(size), colorFilter = ColorFilter.tint(tint))

@Composable
fun GlassButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    val palette = LocalPalette.current
    val content = if (primary) palette.onAccent else palette.ink
    Row(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .press(enabled = enabled, onClick = onClick)
            .glass(Round, tint = if (primary) palette.accent.copy(alpha = 0.88f) else palette.glass, blur = 4.dp, depth = 12.dp)
            .defaultMinSize(minHeight = 50.dp)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, tint = content, size = 19.dp)
        Text(text, style = Type.strong, color = content, maxLines = 1)
    }
}

@Composable
fun RoundButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier
            .semantics { contentDescription = label }
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .press(enabled = enabled, onClick = onClick)
            .glass(Round, blur = 4.dp, depth = 12.dp)
            .size(48.dp),
        contentAlignment = Alignment.Center,
    ) { Icon(icon) }
}

/** Grupo de filas sobre una sola lámina, como los de Ajustes. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().glass().padding(vertical = 6.dp), content = content)
}

@Composable
fun Item(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    @DrawableRes icon: Int? = null,
    tint: Color = LocalPalette.current.accent,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    Row(
        (if (onClick != null) modifier.press(onClick = onClick) else modifier)
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, tint = tint)
        Column(Modifier.weight(1f)) {
            Text(title)
            if (detail != null) Text(detail, style = Type.small, color = LocalPalette.current.soft)
        }
        if (trailing != null) trailing()
        else if (onClick != null) Icon(app.celio.R.drawable.ic_chevron_right, tint = LocalPalette.current.soft, size = 18.dp)
    }
}

/** Selector de opciones que se excluyen. */
@Composable
fun <T> Segments(options: List<T>, selected: T?, label: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val palette = LocalPalette.current
    Row(modifier.fillMaxWidth().clip(Round).background(palette.fill).padding(4.dp)) {
        for (option in options) {
            val active = option == selected
            val back by animateColorAsState(if (active) palette.accent else palette.accent.copy(alpha = 0f), label = "opción")
            Box(
                Modifier
                    .weight(1f)
                    .press(role = Role.RadioButton) { onSelect(option) }
                    .clip(Round)
                    .background(back)
                    .height(40.dp),
                contentAlignment = Alignment.Center,
            ) { Text(label(option), style = Type.small, color = if (active) palette.onAccent else palette.ink, maxLines = 1) }
        }
    }
}

@Composable
fun Field(
    value: String,
    onValue: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    style: TextStyle = Type.body,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    trailing: @Composable (() -> Unit)? = null,
) {
    val palette = LocalPalette.current
    Row(
        modifier.fillMaxWidth().glass(Round, blur = 6.dp, depth = 10.dp).defaultMinSize(minHeight = 50.dp).padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, tint = palette.soft, size = 19.dp)
        BasicTextField(
            value,
            onValue,
            Modifier.weight(1f).padding(vertical = 13.dp).semantics { contentDescription = placeholder },
            singleLine = true,
            textStyle = style.copy(color = palette.ink),
            cursorBrush = SolidColor(palette.accent),
            keyboardOptions = keyboard,
            keyboardActions = actions,
        ) { field ->
            if (value.isEmpty()) Text(placeholder, style = style, color = palette.soft, maxLines = 1)
            field()
        }
        trailing?.invoke()
    }
}
