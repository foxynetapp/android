package net.foxynet.foxy.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import kotlin.math.max
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp

/** The haze source behind every glass surface (the background + globe layer); null = nothing to blur. */
val LocalHaze = staticCompositionLocalOf<HazeState?> { null }

enum class GlassLevel { Glass, Bar, Strong }

/**
 * Liquid glass: a 145° sheen over a blurred backdrop, a 1px light border, an inset top
 * highlight and bottom lowlight, a soft drop shadow. Solid tokens when blur is unavailable (Android < 12) or
 * off. Never put glass inside glass: children use [flat].
 */
fun Modifier.glass(colors: FoxyColors, haze: HazeState?, level: GlassLevel = GlassLevel.Glass, shape: Shape = RoundedCornerShape(16.dp)): Modifier {
    val r = when (level) { GlassLevel.Glass -> colors.glass; GlassLevel.Bar -> colors.bar; GlassLevel.Strong -> colors.strong }
    val base = this.dropShadow(shape, Shadow(radius = r.dropBlur, color = r.drop, offset = DpOffset(0.dp, r.dropY)))
    if (colors.solidSurfaces || haze == null) {
        return base.clip(shape).background(colors.solid).border(1.dp, r.border, shape)
    }
    val sheen = Brush.linearGradient(listOf(r.from, r.to), start = Offset.Zero, end = Offset(0.82f, 1f) * 1000f)
    return base.clip(shape)
        .hazeBlur(HazeInput.Sources(haze), HazeBlurStyle {
            blurRadius(r.blur)
            noiseFactor(0f)
            colorEffects(listOf(HazeColorEffect.tint(sheen)))
        })
        .border(1.dp, r.border, shape)
        .drawWithContent {
            drawContent()
            drawLine(r.highlight, Offset(size.height * 0f + 8f, 1f), Offset(size.width - 8f, 1f), 1f)
            drawLine(r.lowlight, Offset(8f, size.height - 1f), Offset(size.width - 8f, size.height - 1f), 1f)
        }
}

/** A flat element on glass: soft tint fill and a thin border (never glass on glass). */
fun Modifier.flat(colors: FoxyColors, shape: Shape = RoundedCornerShape(12.dp)): Modifier =
    clip(shape).background(colors.flat).border(1.dp, colors.fieldBorder, shape)

@Composable
fun GlassBox(modifier: Modifier = Modifier, level: GlassLevel = GlassLevel.Glass, shape: Shape = RoundedCornerShape(16.dp), content: @Composable BoxScope.() -> Unit) {
    Box(modifier.glass(Foxy.colors, LocalHaze.current, level, shape), content = content)
}

/** The page background: the base colour under three brand-orange elliptical glows. */
fun Modifier.foxyBackground(colors: FoxyColors): Modifier = drawBehind {
    drawRect(colors.bg)
    data class G(val rx: Float, val ry: Float, val cx: Float, val cy: Float, val c: Color, val a: Float, val stop: Float)
    val brand = Color(215, 63, 0)
    val glows = if (colors.dark) listOf(
        G(1.30f, 0.55f, 0.50f, -0.08f, brand, 0.30f, 0.62f),
        G(0.90f, 0.45f, 1.05f, 1.02f, brand, 0.18f, 0.70f),
        G(0.70f, 0.40f, -0.10f, 0.70f, Color(190, 54, 0), 0.10f, 0.70f),
    ) else listOf(
        G(1.30f, 0.55f, 0.50f, -0.08f, brand, 0.16f, 0.62f),
        G(0.90f, 0.45f, 1.05f, 1.02f, Color(255, 138, 92), 0.20f, 0.70f),
        G(0.70f, 0.40f, -0.10f, 0.70f, brand, 0.07f, 0.70f),
    )
    for (g in glows.asReversed()) {
        val center = Offset(g.cx * size.width, g.cy * size.height)
        val rx = max(g.rx * g.stop * size.width, 1f)
        val ry = g.ry * g.stop * size.height
        scale(1f, ry / rx, center) {
            drawCircle(Brush.radialGradient(listOf(g.c.copy(alpha = g.a), g.c.copy(alpha = 0f)), center, rx), rx, center)
        }
    }
}

/**
 * A soft glow outside a rounded rect only (CSS `box-shadow: 0 0 r color` on glass): nothing shows through the
 * translucent surface itself.
 */
fun Modifier.outerGlow(color: Color, radius: Dp, corner: Dp): Modifier = drawBehind {
    val cr = corner.toPx()
    val outline = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(cr))) }
    clipPath(outline, ClipOp.Difference) {
        drawIntoCanvas { canvas ->
            val paint = android.graphics.Paint().apply {
                isAntiAlias = true
                this.color = android.graphics.Color.TRANSPARENT
                setShadowLayer(radius.toPx() / 2f, 0f, 0f, color.toArgb())
            }
            canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, cr, cr, paint)
        }
    }
}

/** The card sheet over the globe: a nearly invisible blur layer (18px blur), rounded top. */
fun Modifier.sheetBlur(colors: FoxyColors, haze: HazeState?, shape: Shape): Modifier {
    val tint = colors.bg.copy(alpha = if (colors.solidSurfaces || haze == null) 0.92f else 0.16f)
    if (colors.solidSurfaces || haze == null) return background(tint, shape)
    return hazeBlur(HazeInput.Sources(haze), HazeBlurStyle {
        blurRadius(18.dp)
        noiseFactor(0f)
        colorEffects(listOf(HazeColorEffect.tint(tint)))
        blurredEdgeTreatment(androidx.compose.ui.draw.BlurredEdgeTreatment(shape))
    })
}
