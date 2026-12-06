package app.carnetduo.view

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import app.carnetduo.data.GEdge
import app.carnetduo.data.GNode
import app.carnetduo.data.InkItem
import app.carnetduo.data.NoteImage
import app.carnetduo.data.NotePage
import app.carnetduo.data.Pen
import app.carnetduo.data.Plot
import app.carnetduo.data.Shape
import app.carnetduo.data.ShapeKind
import app.carnetduo.data.makeBrush
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

// ======================================================================== traits : lecture / reconstruction

private class Pt(
    val x: Float, val y: Float, val t: Long, val type: InputToolType,
    val unit: Float, val p: Float, val tilt: Float, val orient: Float,
)

private fun pointsOf(s: Stroke): List<Pt> {
    val b = s.inputs
    val out = ArrayList<Pt>(b.size)
    val tmp = StrokeInput()
    for (i in 0 until b.size) {
        val q = b.populate(i, tmp)
        out.add(Pt(q.x, q.y, q.elapsedTimeMillis, q.toolType, q.strokeUnitLengthCm, q.pressure, q.tiltRadians, q.orientationRadians))
    }
    return out
}

private fun build(pen: Pen, s: Stroke, pts: List<Pt>, dx: Float = 0f, dy: Float = 0f): InkItem? {
    if (pts.size < 2) return null
    val batch = MutableStrokeInputBatch()
    var lx = Float.NaN; var ly = Float.NaN; var lt = Long.MIN_VALUE
    val poly = ArrayList<Float>()
    for (q in pts) {
        if (q.x == lx && q.y == ly) continue
        val t = max(q.t, lt)
        batch.add(
            type = q.type, x = q.x + dx, y = q.y + dy, elapsedTimeMillis = t,
            strokeUnitLengthCm = q.unit, pressure = q.p, tiltRadians = q.tilt, orientationRadians = q.orient,
        )
        if (poly.isEmpty() || hypot(q.x + dx - poly[poly.size - 2], q.y + dy - poly[poly.size - 1]) > 3f) { poly.add(q.x + dx); poly.add(q.y + dy) }
        lx = q.x; ly = q.y; lt = t
    }
    if (batch.size < 2) return null
    val last = pts.last()
    if (poly.size < 4 || poly[poly.size - 2] != last.x + dx) { poly.add(last.x + dx); poly.add(last.y + dy) }
    return InkItem(pen, Stroke(s.brush, batch), poly.toFloatArray())
}

/** Copie d'un trait décalé de (dx, dy). */
fun translated(item: InkItem, dx: Float, dy: Float): InkItem =
    build(item.pen, item.stroke, pointsOf(item.stroke), dx, dy) ?: item

/**
 * Gomme par zone : enlève du trait la partie à moins de [r] du point (x, y).
 * Renvoie null si le trait n'est pas touché, sinon les morceaux restants (éventuellement aucun).
 */
fun cutInk(item: InkItem, x: Float, y: Float, r: Float): List<InkItem>? {
    if (!item.hit(x, y, r)) return null
    val src = pointsOf(item.stroke)
    if (src.isEmpty()) return emptyList()
    val rr = r + item.halfWidth * 0.6f
    // Densifie pour que la coupe tombe au bon endroit
    val step = max(1.5f, rr / 3f)
    val dense = ArrayList<Pt>(src.size * 2)
    dense.add(src[0])
    for (i in 1 until src.size) {
        val a = src[i - 1]; val b = src[i]
        val d = hypot(b.x - a.x, b.y - a.y)
        val n = (d / step).toInt()
        for (k in 1 until n) {
            val f = k / n.toFloat()
            val p = if (a.p < 0f || b.p < 0f) a.p else a.p + (b.p - a.p) * f
            dense.add(Pt(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, a.t + ((b.t - a.t) * f).toLong(), a.type, a.unit, p, a.tilt, a.orient))
        }
        dense.add(b)
    }
    val out = ArrayList<InkItem>()
    var run = ArrayList<Pt>()
    var touched = false
    for (q in dense) {
        if (hypot(q.x - x, q.y - y) < rr) {
            touched = true
            if (run.size >= 2) build(item.pen, item.stroke, run)?.let { out.add(it) }
            run = ArrayList()
        } else run.add(q)
    }
    if (!touched) return null
    if (run.size >= 2) build(item.pen, item.stroke, run)?.let { out.add(it) }
    // Les miettes trop courtes disparaissent
    return out.filter { it.poly.size >= 4 && polyLen(it.poly) > rr * 0.5f }
}

private fun polyLen(p: FloatArray): Float {
    var l = 0f; var i = 2
    while (i + 1 < p.size) { l += hypot(p[i] - p[i - 2], p[i + 1] - p[i - 1]); i += 2 }
    return l
}

/** Trait d'encre (stylo, sans pression) qui suit une polyligne. */
fun inkFromPolyline(pts: List<FloatArray>, color: Int, width: Float): InkItem? {
    if (pts.size < 2) return null
    val batch = MutableStrokeInputBatch()
    val poly = ArrayList<Float>()
    var t = 0L
    var lx = Float.NaN; var ly = Float.NaN
    for (q in pts) {
        if (q[0] == lx && q[1] == ly) continue
        batch.add(InputToolType.STYLUS, q[0], q[1], t)
        t += 4
        poly.add(q[0]); poly.add(q[1]); lx = q[0]; ly = q[1]
    }
    if (batch.size < 2) return null
    return InkItem(Pen.PEN, Stroke(makeBrush(Pen.PEN, color, width), batch), poly.toFloatArray())
}

/** Convertit une forme en traits d'encre (pour pouvoir la gommer par morceaux). */
fun shapeToInk(s: Shape): List<InkItem> {
    val path = Path(shapePath(s))
    if (s.kind == ShapeKind.ARROW || s.kind == ShapeKind.DOUBLE_ARROW) {
        val (a, b) = s.pts
        path.addPath(head(a, b, s.width))
        if (s.kind == ShapeKind.DOUBLE_ARROW) path.addPath(head(b, a, s.width))
    }
    if (s.rot != 0f && (s.kind == ShapeKind.RECT || s.kind == ShapeKind.ELLIPSE)) {
        val r = rectOf(s)
        path.transform(Matrix().apply { setRotate(Math.toDegrees(s.rot.toDouble()).toFloat(), r.centerX(), r.centerY()) })
    }
    val out = ArrayList<InkItem>()
    val pm = PathMeasure(path, false)
    val pos = FloatArray(2)
    do {
        val len = pm.length
        if (len < 1f) continue
        val n = max(2, (len / 2.5f).toInt())
        val pts = ArrayList<FloatArray>()
        for (k in 0..n) { pm.getPosTan(len * k / n, pos, null); pts.add(pos.copyOf()) }
        inkFromPolyline(pts, s.color, s.width)?.let { out.add(it) }
    } while (pm.nextContour())
    return out
}

private fun head(from: FloatArray, to: FloatArray, w: Float): Path {
    val ang = atan2(to[1] - from[1], to[0] - from[0])
    val len = max(16f, w * 4.5f)
    return Path().apply {
        moveTo(to[0] - len * cos(ang - 0.45f), to[1] - len * sin(ang - 0.45f))
        lineTo(to[0], to[1])
        lineTo(to[0] - len * cos(ang + 0.45f), to[1] - len * sin(ang + 0.45f))
    }
}

// ======================================================================== instantané d'une page (annuler / rétablir)

fun Shape.dup() = Shape(kind, pts.map { it.copyOf() }.toMutableList(), color, width, dashed, rot)
fun NoteImage.dup(newId: String = id) = NoteImage(newId, x, y, w, h, linkPage)

class PageSnap(
    val strokes: List<InkItem>, val shapes: List<Shape>, val images: List<NoteImage>,
    val graph: Pair<List<GNode>, List<GEdge>>, val plots: List<Plot>,
)

fun NotePage.snap() = PageSnap(strokes.toList(), shapes.map { it.dup() }, images.map { it.dup() }, graphSnapshot(), plots.map { it.dup() })
fun NotePage.restore(s: PageSnap) {
    strokes.clear(); strokes.addAll(s.strokes)
    shapes.clear(); shapes.addAll(s.shapes.map { it.dup() })
    images.clear(); images.addAll(s.images.map { it.dup() })
    restoreGraph(s.graph)
    plots.clear(); plots.addAll(s.plots.map { it.dup() })
}

// ======================================================================== sélection au lasso et presse-papiers

class Lasso(
    val page: Int,
    val strokes: MutableList<InkItem>,
    val shapes: MutableList<Shape>,
    val images: MutableList<NoteImage>,
    val nodes: MutableList<GNode>,
    val plots: MutableList<Plot> = mutableListOf(),
) {
    fun isEmpty() = strokes.isEmpty() && shapes.isEmpty() && images.isEmpty() && nodes.isEmpty() && plots.isEmpty()
}

fun pointInPoly(poly: FloatArray, x: Float, y: Float): Boolean {
    var inside = false
    val n = poly.size / 2
    var j = n - 1
    for (i in 0 until n) {
        val xi = poly[2 * i]; val yi = poly[2 * i + 1]; val xj = poly[2 * j]; val yj = poly[2 * j + 1]
        if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
        j = i
    }
    return inside
}

fun lassoPick(page: Int, pg: NotePage, poly: FloatArray): Lasso {
    val strokes = pg.strokes.filter { s ->
        val n = s.poly.size / 2
        n > 0 && (0 until n).count { pointInPoly(poly, s.poly[2 * it], s.poly[2 * it + 1]) } >= max(1, (n * 0.6f).toInt())
    }
    val shapes = pg.shapes.filter { val b = bounds(it); pointInPoly(poly, b.centerX(), b.centerY()) }
    val images = pg.images.filter { pointInPoly(poly, it.x + it.w / 2, it.y + it.h / 2) }
    val nodes = pg.nodes.filter { pointInPoly(poly, it.x, it.y) }
    val plots = pg.plots.filter { pointInPoly(poly, it.x + it.w / 2, it.y + it.h / 2) }
    return Lasso(page, strokes.toMutableList(), shapes.toMutableList(), images.toMutableList(), nodes.toMutableList(), plots.toMutableList())
}

fun lassoBounds(l: Lasso): RectF {
    val r = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
    fun add(x0: Float, y0: Float, x1: Float, y1: Float) { r.left = minOf(r.left, x0); r.top = minOf(r.top, y0); r.right = maxOf(r.right, x1); r.bottom = maxOf(r.bottom, y1) }
    for (s in l.strokes) {
        val h = s.halfWidth; var i = 0
        while (i + 1 < s.poly.size) { add(s.poly[i] - h, s.poly[i + 1] - h, s.poly[i] + h, s.poly[i + 1] + h); i += 2 }
    }
    for (s in l.shapes) { val b = bounds(s); add(b.left, b.top, b.right, b.bottom) }
    for (im in l.images) add(im.x, im.y, im.x + im.w, im.y + im.h)
    for (n in l.nodes) add(n.x - n.r, n.y - n.r, n.x + n.r, n.y + n.r)
    for (p in l.plots) add(p.x, p.y, p.x + p.w, p.y + p.h)
    if (r.left > r.right) r.set(0f, 0f, 0f, 0f)
    return r
}

/** Contenu copié : survit au changement de cahier tant que l'application reste ouverte. */
class Clip(
    val strokes: List<InkItem>,
    val shapes: List<Shape>,
    val images: List<Pair<NoteImage, Bitmap>>,
    val nodes: List<GNode>,
    val edges: List<GEdge>,
    val sourceNb: String,
    val sourcePage: Int,
    val plots: List<Plot> = emptyList(),
)

object Clipboard {
    var clip by mutableStateOf<Clip?>(null)
}

fun newId() = java.util.UUID.randomUUID().toString().take(10)

/** Copie d'un nœud avec un nouvel identifiant, décalé. */
fun GNode.moved(newId: String, dx: Float, dy: Float) = GNode(newId, x + dx, y + dy, r, initial, final, label.toMutableList(), color)
fun GEdge.relinked(newId: String, from: String, to: String) = GEdge(newId, from, to, directed, bend, loopAngle, label.toMutableList(), color)
