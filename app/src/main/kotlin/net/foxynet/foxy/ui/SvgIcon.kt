package net.foxynet.foxy.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon as M3Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap

/**
 * Builds an [ImageVector] from 24x24 SVG icon bodies (`path`, `circle`, `rect`, `g` with
 * `fill`/`stroke="none"`/`rotate`). Black ink: callers tint it.
 */
object SvgIcons {
    private val cache = ConcurrentHashMap<Pair<Icon, Float>, ImageVector>()

    fun vector(icon: Icon, stroke: Float = icon.stroke): ImageVector = cache.getOrPut(icon to stroke) { build(icon, stroke) }

    private val tag = Regex("""<(/?)(\w+)([^>]*?)(/?)>""")
    private val attr = Regex("""([\w-]+)="([^"]*)"""")

    private fun build(icon: Icon, stroke: Float): ImageVector {
        val b = ImageVector.Builder(icon.name, 24.dp, 24.dp, 24f, 24f)
        // group stack: (filled, stroked)
        val styles = ArrayDeque<Pair<Boolean, Boolean>>().apply { add(false to true) }
        for (m in tag.findAll(icon.svg)) {
            val (close, name, rest, self) = m.destructured
            val a = attr.findAll(rest).associate { it.groupValues[1] to it.groupValues[2] }
            if (name == "g") {
                if (close == "/") { styles.removeLast(); b.clearGroup(); continue }
                val (f0, s0) = styles.last()
                styles.add((a["fill"]?.let { it != "none" } ?: f0) to (a["stroke"]?.let { it != "none" } ?: s0))
                val rot = a["transform"]?.let { Regex("""rotate\(([-\d.]+) ([-\d.]+) ([-\d.]+)\)""").find(it) }
                if (rot != null) {
                    val (deg, px, py) = rot.destructured
                    b.addGroup(rotate = deg.toFloat(), pivotX = px.toFloat(), pivotY = py.toFloat())
                } else b.addGroup()
                if (self == "/") { styles.removeLast(); b.clearGroup() }
                continue
            }
            if (close == "/") continue
            val d = when (name) {
                "path" -> a["d"]
                "circle" -> {
                    val cx = a.f("cx"); val cy = a.f("cy"); val r = a.f("r")
                    "M${cx - r},${cy}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0z"
                }
                "rect" -> {
                    val x = a.f("x"); val y = a.f("y"); val w = a.f("width"); val h = a.f("height"); val r = a["rx"]?.toFloat() ?: 0f
                    "M${x + r},${y}h${w - 2 * r}a$r,$r 0 0 1 $r,${r}v${h - 2 * r}a$r,$r 0 0 1 ${-r},${r}h${-(w - 2 * r)}a$r,$r 0 0 1 ${-r},${-r}v${-(h - 2 * r)}a$r,$r 0 0 1 $r,${-r}z"
                }
                else -> null
            } ?: continue
            val (gFill, gStroke) = styles.last()
            val filled = a["fill"]?.let { it != "none" } ?: gFill
            val stroked = a["stroke"]?.let { it != "none" } ?: gStroke
            b.addPath(
                pathData = PathParser().parsePathString(d).toNodes(),
                fill = if (filled) SolidColor(Color.Black) else null,
                stroke = if (stroked) SolidColor(Color.Black) else null,
                strokeLineWidth = stroke,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        return b.build()
    }

    private fun Map<String, String>.f(k: String) = this[k]?.toFloatOrNull() ?: 0f
}

/** An icon from [Icon] at [size], tinted; decorative unless [label] is given. */
@Composable
fun FIcon(icon: Icon, tint: Color, size: Dp = 20.dp, label: String? = null, stroke: Float = icon.stroke, modifier: Modifier = Modifier) {
    M3Icon(SvgIcons.vector(icon, stroke), contentDescription = label, tint = tint, modifier = modifier.size(size))
}
