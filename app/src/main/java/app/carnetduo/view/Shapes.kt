package app.carnetduo.view

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.carnetduo.data.Shape
import app.carnetduo.data.ShapeKind
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
}

/** Dessine la forme (coordonnées de page) avec la matrice page → écran [m]. */
fun drawShape(c: Canvas, s: Shape, m: Matrix, colorOverride: Int? = null) {
    c.save()
    c.concat(m)
    shapePaint.color = colorOverride ?: s.color
    shapePaint.strokeWidth = s.width
    shapePaint.pathEffect = if (s.dashed) DashPathEffect(floatArrayOf(s.width * 3f + 6f, s.width * 2.5f + 6f), 0f) else null
    c.drawPath(shapePath(s), shapePaint)
    shapePaint.pathEffect = null
    // Pointes de flèche (toujours en trait plein)
    if (s.kind == ShapeKind.ARROW || s.kind == ShapeKind.DOUBLE_ARROW) {
        val (a, b) = s.pts
        c.drawPath(arrowHead(a, b, s.width), shapePaint)
        if (s.kind == ShapeKind.DOUBLE_ARROW) c.drawPath(arrowHead(b, a, s.width), shapePaint)
    }
    c.restore()
}

private fun arrowHead(from: FloatArray, to: FloatArray, w: Float): Path {
    val ang = atan2(to[1] - from[1], to[0] - from[0])
    val len = max(16f, w * 4.5f)
    val spread = 0.45f
    return Path().apply {
        moveTo(to[0] - len * cos(ang - spread), to[1] - len * sin(ang - spread))
        lineTo(to[0], to[1])
        lineTo(to[0] - len * cos(ang + spread), to[1] - len * sin(ang + spread))
    }
}

fun shapePath(s: Shape): Path {
    val p = Path()
    val pts = s.pts
    when (s.kind) {
        ShapeKind.LINE, ShapeKind.ARROW, ShapeKind.DOUBLE_ARROW -> {
            p.moveTo(pts[0][0], pts[0][1]); p.lineTo(pts[1][0], pts[1][1])
        }
        ShapeKind.RECT -> p.addRect(rectOf(s), Path.Direction.CW)
        ShapeKind.ELLIPSE -> p.addOval(rectOf(s), Path.Direction.CW)
        ShapeKind.POLYGON -> {
            p.moveTo(pts[0][0], pts[0][1])
            for (i in 1 until pts.size) p.lineTo(pts[i][0], pts[i][1])
            if (pts.size >= 3) p.close()
        }
        ShapeKind.SPRING -> {
            val (a, b) = pts
            val dx = b[0] - a[0]; val dy = b[1] - a[1]
            val len = hypot(dx, dy)
            if (len < 1f) { p.moveTo(a[0], a[1]); return p }
            val ux = dx / len; val uy = dy / len
            val nx = -uy; val ny = ux
            val lead = len * 0.12f
            val coils = max(4, (len / 22f).toInt())
            val amp = 10f + s.width * 1.5f
            p.moveTo(a[0], a[1])
            p.lineTo(a[0] + ux * lead, a[1] + uy * lead)
            val body = len - 2 * lead
            val steps = coils * 2
            for (i in 1..steps) {
                val t = lead + body * (i - 0.5f) / steps
                val side = if (i % 2 == 1) amp else -amp
                p.lineTo(a[0] + ux * t + nx * side, a[1] + uy * t + ny * side)
            }
            p.lineTo(b[0] - ux * lead, b[1] - uy * lead)
            p.lineTo(b[0], b[1])
        }
    }
    return p
}

fun rectOf(s: Shape) = RectF(
    min(s.pts[0][0], s.pts[1][0]), min(s.pts[0][1], s.pts[1][1]),
    max(s.pts[0][0], s.pts[1][0]), max(s.pts[0][1], s.pts[1][1]),
)

/** Points de contrôle affichés et déplaçables. */
fun handles(s: Shape): List<FloatArray> = when (s.kind) {
    ShapeKind.RECT, ShapeKind.ELLIPSE -> {
        val r = rectOf(s)
        listOf(floatArrayOf(r.left, r.top), floatArrayOf(r.right, r.top), floatArrayOf(r.right, r.bottom), floatArrayOf(r.left, r.bottom))
    }
    else -> s.pts
}

/** Déplace le point de contrôle [i] en (x, y). */
fun moveHandle(s: Shape, i: Int, x: Float, y: Float) {
    when (s.kind) {
        ShapeKind.RECT, ShapeKind.ELLIPSE -> {
            s.normalize()
            val a = s.pts[0]; val b = s.pts[1]
            when (i) {
                0 -> { a[0] = x; a[1] = y }
                1 -> { b[0] = x; a[1] = y }
                2 -> { b[0] = x; b[1] = y }
                3 -> { a[0] = x; b[1] = y }
            }
        }
        else -> { s.pts[i][0] = x; s.pts[i][1] = y }
    }
}

/** Nouvelle position d'une poignée de rectangle/ellipse après normalisation (le coin peut avoir changé de rôle). */
fun handleIndexAfter(s: Shape, x: Float, y: Float): Int =
    handles(s).withIndex().minByOrNull { hypot(it.value[0] - x, it.value[1] - y) }?.index ?: 0

private fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax; val dy = by - ay
    val l = dx * dx + dy * dy
    val t = if (l > 0f) (((px - ax) * dx + (py - ay) * dy) / l).coerceIn(0f, 1f) else 0f
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}

private fun outline(s: Shape): List<FloatArray> = when (s.kind) {
    ShapeKind.RECT -> handles(s) + listOf(handles(s)[0])
    ShapeKind.ELLIPSE -> {
        val r = rectOf(s)
        (0..48).map { val a = it / 48f * 6.2832f; floatArrayOf(r.centerX() + r.width() / 2 * cos(a), r.centerY() + r.height() / 2 * sin(a)) }
    }
    ShapeKind.POLYGON -> if (s.pts.size >= 3) s.pts + listOf(s.pts[0]) else s.pts
    else -> s.pts
}

fun distToOutline(s: Shape, x: Float, y: Float): Float {
    val o = outline(s)
    if (o.size == 1) return hypot(o[0][0] - x, o[0][1] - y)
    var d = Float.MAX_VALUE
    for (i in 1 until o.size) d = min(d, segDist(x, y, o[i - 1][0], o[i - 1][1], o[i][0], o[i][1]))
    return d
}

private fun inside(s: Shape, x: Float, y: Float): Boolean = when (s.kind) {
    ShapeKind.RECT -> rectOf(s).contains(x, y)
    ShapeKind.ELLIPSE -> {
        val r = rectOf(s)
        val rx = r.width() / 2; val ry = r.height() / 2
        rx > 0 && ry > 0 && ((x - r.centerX()) / rx).let { it * it } + ((y - r.centerY()) / ry).let { it * it } <= 1f
    }
    ShapeKind.POLYGON -> {
        var c = false
        val p = s.pts
        var j = p.size - 1
        for (i in p.indices) {
            if ((p[i][1] > y) != (p[j][1] > y) && x < (p[j][0] - p[i][0]) * (y - p[i][1]) / (p[j][1] - p[i][1]) + p[i][0]) c = !c
            j = i
        }
        c
    }
    else -> false
}

fun hitShape(s: Shape, x: Float, y: Float, tol: Float): Boolean =
    distToOutline(s, x, y) < tol + s.width / 2 || inside(s, x, y)

fun translate(s: Shape, dx: Float, dy: Float) { for (p in s.pts) { p[0] += dx; p[1] += dy } }

// ======================================================================= reconnaissance
/**
 * Reconnaît une forme simple dans un trait (polyligne x,y,x,y…) : segment, rectangle ou ellipse.
 * Renvoie null si le trait ne ressemble à rien de net.
 */
fun recognize(poly: FloatArray, color: Int, width: Float): Shape? {
    val n = poly.size / 2
    if (n < 3) return null
    var len = 0f
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    for (i in 0 until n) {
        val x = poly[2 * i]; val y = poly[2 * i + 1]
        minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
        if (i > 0) len += hypot(x - poly[2 * i - 2], y - poly[2 * i - 1])
    }
    val sx = poly[0]; val sy = poly[1]; val ex = poly[2 * n - 2]; val ey = poly[2 * n - 1]
    val chord = hypot(ex - sx, ey - sy)
    val size = max(maxX - minX, maxY - minY)
    if (size < 20f) return null
    if (chord / len > 0.92f) {
        return Shape(ShapeKind.LINE, mutableListOf(floatArrayOf(sx, sy), floatArrayOf(ex, ey)), color, width)
    }
    val closed = chord < 0.25f * size
    if (!closed) return null
    val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
    val rx = max(1f, (maxX - minX) / 2); val ry = max(1f, (maxY - minY) / 2)
    var errE = 0f; var errR = 0f
    for (i in 0 until n) {
        val x = poly[2 * i]; val y = poly[2 * i + 1]
        val q = sqrt(((x - cx) / rx).let { it * it } + ((y - cy) / ry).let { it * it })
        errE += abs(q - 1f) * min(rx, ry)
        errR += min(min(abs(x - minX), abs(x - maxX)), min(abs(y - minY), abs(y - maxY)))
    }
    errE /= n; errR /= n
    val best = min(errE, errR)
    if (best > 0.12f * size) return null
    val kind = if (errR < errE) ShapeKind.RECT else ShapeKind.ELLIPSE
    return Shape(kind, mutableListOf(floatArrayOf(minX, minY), floatArrayOf(maxX, maxY)), color, width)
}
