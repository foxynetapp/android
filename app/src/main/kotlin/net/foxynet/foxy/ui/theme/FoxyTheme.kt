package net.foxynet.foxy.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** One glass recipe: a vertical sheen gradient composited over the tint, blur, border and highlights. */
@Immutable
data class Glass(
    val from: Color,
    val to: Color,
    val blur: Dp,
    val border: Color,
    val highlight: Color,
    val lowlight: Color,
    val dropY: Dp,
    val dropBlur: Dp,
    val drop: Color,
)

/** Design tokens. */
@Immutable
data class FoxyColors(
    val dark: Boolean,
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val raised: Color,
    val border: Color,
    val line: Color,
    val fg: Color,
    val fg2: Color,
    val muted: Color,
    val brand: Color,
    val brandSoft: Color,
    val brandFg: Color,
    val ok: Color,
    val okSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val err: Color,
    val errSoft: Color,
    val upload: Color,
    val field: Color,
    val fieldBorder: Color,
    val glass: Glass,
    val bar: Glass,
    val strong: Glass,
    val flat: Color,
    val flatHover: Color,
    val scrim: Color,
    val focus: Color,
    val glow: Color,
    val solid: Color,
    /** Android < 12 (no RenderEffect blur) or the user's reduced transparency: solid surfaces. */
    val solidSurfaces: Boolean,
) {
    companion object {
        val Connected = Color(0xFF22C55E)
        val ConnectedBorder = Color(0xFF4ADE80)
        val ConnectedIcon = Color(0xFF052E16)

        private fun rgb(hex: Long) = Color(0xFF000000 or hex)
        private fun a(hex: Long, alpha: Float) = rgb(hex).copy(alpha = alpha)

        /** White at alpha [a] composited over [bg] tinted at [tint]. */
        private fun whiteOver(bg: Color, a: Float, tint: Float): Color {
            val outA = a + tint * (1 - a)
            if (outA <= 0f) return Color.Transparent
            fun mix(c: Float) = (a + c * tint * (1 - a)) / outA
            return Color(mix(bg.red), mix(bg.green), mix(bg.blue), outA)
        }

        fun dark(solid: Boolean): FoxyColors {
            val bg = rgb(0x070B12)
            fun recipe(from: Float, to: Float, tint: Float, blur: Int, border: Float, hi: Float, dy: Int, db: Int, da: Float) =
                Glass(whiteOver(bg, from, tint), whiteOver(bg, to, tint), blur.dp, a(0xFFFFFF, border), a(0xFFFFFF, hi),
                    a(0xFFFFFF, 0.05f), dy.dp, db.dp, a(0x000000, da))
            return FoxyColors(
                dark = true, bg = bg, surface = rgb(0x0F151E), surface2 = rgb(0x141A22), raised = rgb(0x1D232C),
                border = rgb(0x313843), line = rgb(0x1A212B), fg = rgb(0xE3E8EF), fg2 = rgb(0xC3CCD8), muted = rgb(0x92A0B3),
                brand = rgb(0xD73F00), brandSoft = rgb(0x2F120A), brandFg = rgb(0xFC7852),
                ok = rgb(0x5DBC75), okSoft = rgb(0x0C2111), warn = rgb(0xDF9200), warnSoft = rgb(0x291700),
                err = rgb(0xFD7467), errSoft = rgb(0x2F110E), upload = rgb(0x8E9AFF),
                field = a(0x7F8CA0, 0.10f), fieldBorder = a(0x7F8CA0, 0.20f),
                glass = recipe(0.11f, 0.045f, 0f, 16, 0.14f, 0.22f, 10, 30, 0.28f),
                bar = recipe(0.13f, 0.06f, 0.30f, 22, 0.15f, 0.24f, 10, 30, 0.30f),
                strong = recipe(0.12f, 0.05f, 0.48f, 28, 0.16f, 0.26f, -12, 40, 0.40f),
                flat = Color(0x0FFFFFFF), flatHover = Color(0x1FFFFFFF), scrim = Color(0x9E03060A),
                focus = rgb(0xFC7852), glow = a(0xE3E8EF, 0.22f), solid = rgb(0x151B24), solidSurfaces = solid,
            )
        }

        fun light(solid: Boolean): FoxyColors {
            val bg = rgb(0xFFFFFF)
            fun ink(x: Float) = a(0x1D2736, x)
            fun recipe(from: Float, to: Float, tint: Float, blur: Int, low: Float, dy: Int, db: Int, da: Float) =
                Glass(whiteOver(bg, from, tint), whiteOver(bg, to, tint), blur.dp, a(0xFFFFFF, 0.95f), a(0xFFFFFF, 1f),
                    ink(low), dy.dp, db.dp, ink(da))
            return FoxyColors(
                dark = false, bg = bg, surface = rgb(0xF7FAFF), surface2 = rgb(0xEFF5FD), raised = rgb(0xE2EAF6),
                border = rgb(0xDBE5F2), line = rgb(0xE9EFF7), fg = rgb(0x1D2736), fg2 = rgb(0x455468), muted = rgb(0x59697E),
                brand = rgb(0xD73F00), brandSoft = rgb(0xFFF0EB), brandFg = rgb(0xBE3600),
                ok = rgb(0x017835), okSoft = rgb(0xE6FAE9), warn = rgb(0x905D00), warnSoft = rgb(0xFFF1E0),
                err = rgb(0xC92323), errSoft = rgb(0xFFEFED), upload = rgb(0x4F46E5),
                field = a(0x7F8CA0, 0.10f), fieldBorder = a(0x7F8CA0, 0.20f),
                glass = recipe(0.82f, 0.57f, 0f, 16, 0.04f, 10, 30, 0.10f),
                bar = recipe(0.80f, 0.53f, 0.30f, 22, 0f, 10, 30, 0.12f),
                strong = recipe(0.85f, 0.62f, 0.48f, 28, 0f, -12, 40, 0.14f),
                flat = Color(0x0D1D2736), flatHover = Color(0x1A1D2736), scrim = ink(0.38f),
                focus = rgb(0xBE3600), glow = ink(0.16f), solid = rgb(0xF2F6FC), solidSurfaces = solid,
            )
        }
    }
}

val LocalFoxy = staticCompositionLocalOf { FoxyColors.dark(false) }

object Foxy {
    val colors: FoxyColors @Composable get() = LocalFoxy.current
}

@Composable
fun FoxyTheme(colors: FoxyColors, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalFoxy provides colors, content = content)
}
