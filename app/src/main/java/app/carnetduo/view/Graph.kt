package app.carnetduo.view

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import app.carnetduo.data.GEdge
import app.carnetduo.data.GNode
import app.carnetduo.data.NotePage
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Type de diagramme : règle l'orientation par défaut des arêtes et les boutons proposés. */
enum class GraphKind(val label: String, val glyph: String, val directed: Boolean) {
    GRAPH("Graphe", "⊚", false),
    DIGRAPH("Graphe orienté", "⊚→", true),
    AUTOMATON("Automate", "◎", true),
    TREE("Arbre", "⋔", false),
}

const val NODE_R = 34f

/** Géométrie d'une arête : tracé, extrémité, direction d'arrivée, point d'étiquette, poignée de courbure. */
class EdgeGeom(val path: Path, val end: FloatArray, val endAngle: Float, val labelPt: FloatArray, val handle: FloatArray, val samples: List<FloatArray>)

private fun dir(a: Float) = floatArrayOf(cos(a), sin(a))

fun edgeGeom(e: GEdge, a: GNode, b: GNode): EdgeGeom {
    val path = Path()
    if (a === b || a.id == b.id) {
        val t = e.loopAngle
        val d1 = dir(t - 0.45f); val d2 = dir(t + 0.45f)
        val c1d = dir(t - 0.65f); val c2d = dir(t + 0.65f)
        val p1 = floatArrayOf(a.x + d1[0] * a.r, a.y + d1[1] * a.r)
        val p2 = floatArrayOf(a.x + d2[0] * a.r, a.y + d2[1] * a.r)
        val c1 = floatArrayOf(a.x + c1d[0] * a.r * 3.4f, a.y + c1d[1] * a.r * 3.4f)
        val c2 = floatArrayOf(a.x + c2d[0] * a.r * 3.4f, a.y + c2d[1] * a.r * 3.4f)
        path.moveTo(p1[0], p1[1]); path.cubicTo(c1[0], c1[1], c2[0], c2[1], p2[0], p2[1])
        val dt = dir(t)
        val apex = floatArrayOf(a.x + dt[0] * a.r * 2.75f, a.y + dt[1] * a.r * 2.75f)
        val label = floatArrayOf(a.x + dt[0] * (a.r * 2.75f + 26f), a.y + dt[1] * (a.r * 2.75f + 26f))
        val samples = (0..20).map { i ->
            val u = i / 20f; val v = 1 - u
            floatArrayOf(
                v * v * v * p1[0] + 3 * v * v * u * c1[0] + 3 * v * u * u * c2[0] + u * u * u * p2[0],
                v * v * v * p1[1] + 3 * v * v * u * c1[1] + 3 * v * u * u * c2[1] + u * u * u * p2[1],
            )
        }
        return EdgeGeom(path, p2, atan2(p2[1] - c2[1], p2[0] - c2[0]), label, apex, samples)
    }
    val dx = b.x - a.x; val dy = b.y - a.y
    val len = max(1f, hypot(dx, dy))
    val nx = -dy / len; val ny = dx / len
    val mx = (a.x + b.x) / 2; val my = (a.y + b.y) / 2
    val cx = mx + nx * e.bend * 2; val cy = my + ny * e.bend * 2
    fun toward(n: GNode, tx: Float, ty: Float): FloatArray {
        val l = max(1f, hypot(tx - n.x, ty - n.y))
        return floatArrayOf(n.x + (tx - n.x) / l * n.r, n.y + (ty - n.y) / l * n.r)
    }
    val s = toward(a, cx, cy); val t = toward(b, cx, cy)
    path.moveTo(s[0], s[1]); path.quadTo(cx, cy, t[0], t[1])
    val apex = floatArrayOf(0.25f * s[0] + 0.5f * cx + 0.25f * t[0], 0.25f * s[1] + 0.5f * cy + 0.25f * t[1])
    val side = if (e.bend >= 0f) 1f else -1f
    val label = floatArrayOf(apex[0] + nx * 28f * side, apex[1] + ny * 28f * side)
    val samples = (0..20).map { i ->
        val u = i / 20f; val v = 1 - u
        floatArrayOf(v * v * s[0] + 2 * v * u * cx + u * u * t[0], v * v * s[1] + 2 * v * u * cy + u * u * t[1])
    }
    return EdgeGeom(path, t, atan2(t[1] - cy, t[0] - cx), label, apex, samples)
}

fun distToEdge(g: EdgeGeom, x: Float, y: Float): Float {
    var d = Float.MAX_VALUE
    for (i in 1 until g.samples.size) {
        val a = g.samples[i - 1]; val b = g.samples[i]
        val ex = b[0] - a[0]; val ey = b[1] - a[1]
        val l = ex * ex + ey * ey
        val t = if (l > 0) (((x - a[0]) * ex + (y - a[1]) * ey) / l).coerceIn(0f, 1f) else 0f
        d = min(d, hypot(x - (a[0] + t * ex), y - (a[1] + t * ey)))
    }
    return d
}

private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; strokeCap = Paint.Cap.ROUND }
private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
private val nodeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
private val nodeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f }
private val selRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f; color = 0xFFE0703A.toInt() }
private val handleDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE0703A.toInt() }

private fun arrowHead(c: Canvas, x: Float, y: Float, ang: Float, color: Int) {
    headPaint.color = color
    val l = 16f; val w = 0.42f
    val p = Path().apply {
        moveTo(x, y)
        lineTo(x - l * cos(ang - w), y - l * sin(ang - w))
        lineTo(x - l * cos(ang + w), y - l * sin(ang + w))
        close()
    }
    c.drawPath(p, headPaint)
}

/**
 * Dessine nœuds et arêtes d'une page (coordonnées de page, matrice page → écran [m]).
 * [drawInk] dessine les étiquettes manuscrites avec leur matrice.
 */
fun drawGraph(
    c: Canvas, page: NotePage, m: Matrix,
    drawInk: (androidx.ink.strokes.Stroke, Matrix) -> Unit,
    selNode: String? = null, selEdge: String? = null,
    draft: Pair<GNode, FloatArray>? = null,
) {
    if (page.nodes.isEmpty() && draft == null) return
    c.save(); c.concat(m)
    for (e in page.edges) {
        val a = page.node(e.from) ?: continue; val b = page.node(e.to) ?: continue
        val g = edgeGeom(e, a, b)
        edgePaint.color = e.color
        strokeMaybeRough(c, g.path, edgePaint, app.carnetduo.Prefs.handDrawn, e.id.hashCode())
        if (e.directed) arrowHead(c, g.end[0], g.end[1], g.endAngle, e.color)
        if (e.id == selEdge) {
            c.drawPath(g.path, selRing.apply { alpha = 120 })
            selRing.alpha = 255
            c.drawCircle(g.handle[0], g.handle[1], 11f, handleDot)
        }
    }
    if (draft != null) {
        val (n, p) = draft
        edgePaint.color = 0xFFE0703A.toInt()
        c.drawLine(n.x, n.y, p[0], p[1], edgePaint)
    }
    for (n in page.nodes) {
        nodeStroke.color = n.color
        c.drawCircle(n.x, n.y, n.r, nodeFill)
        if (app.carnetduo.Prefs.handDrawn) {
            drawRough(c, Path().apply { addCircle(n.x, n.y, n.r, Path.Direction.CW) }, nodeStroke, n.id.hashCode())
            if (n.final) drawRough(c, Path().apply { addCircle(n.x, n.y, n.r - 7f, Path.Direction.CW) }, nodeStroke, n.id.hashCode() + 1)
        } else {
            c.drawCircle(n.x, n.y, n.r, nodeStroke)
            if (n.final) c.drawCircle(n.x, n.y, n.r - 7f, nodeStroke)
        }
        if (n.initial) {
            edgePaint.color = n.color
            c.drawLine(n.x - n.r - 50f, n.y, n.x - n.r - 2f, n.y, edgePaint)
            arrowHead(c, n.x - n.r, n.y, 0f, n.color)
        }
        if (n.id == selNode) c.drawCircle(n.x, n.y, n.r + 8f, selRing)
    }
    c.restore()
    // Étiquettes manuscrites (suivent leur nœud ou leur arête)
    for (n in page.nodes) for (l in n.label) drawInk(l.ink.stroke, Matrix(m).apply { preTranslate(n.x - l.ox, n.y - l.oy) })
    for (e in page.edges) {
        if (e.label.isEmpty()) continue
        val a = page.node(e.from) ?: continue; val b = page.node(e.to) ?: continue
        val lp = edgeGeom(e, a, b).labelPt
        for (l in e.label) drawInk(l.ink.stroke, Matrix(m).apply { preTranslate(lp[0] - l.ox, lp[1] - l.oy) })
    }
}

/** Dispose en arbre le sous-arbre issu de [rootId] (arêtes parent → enfant), racine fixe. */
fun layoutTree(page: NotePage, rootId: String) {
    val root = page.node(rootId) ?: return
    val seen = HashSet<String>()
    fun children(id: String): List<GNode> = page.edges
        .filter { it.from == id && it.to != id }
        .mapNotNull { page.node(it.to) }
        .filter { it.id !in seen }
        .sortedBy { it.x }
    val gapX = 30f; val levelGap = 120f
    val width = HashMap<String, Float>()
    val kids = HashMap<String, List<GNode>>()
    fun measure(n: GNode): Float {
        seen.add(n.id)
        val ch = children(n.id)
        ch.forEach { seen.add(it.id) }
        kids[n.id] = ch
        val w = max(2 * n.r + gapX, ch.sumOf { measure(it).toDouble() }.toFloat())
        width[n.id] = w
        return w
    }
    measure(root)
    fun place(n: GNode, left: Float, y: Float) {
        n.x = left + width[n.id]!! / 2; n.y = y
        var x = left
        val ch = kids[n.id].orEmpty()
        val total = ch.sumOf { width[it.id]!!.toDouble() }.toFloat()
        x += (width[n.id]!! - total) / 2
        for (k in ch) { place(k, x, y + levelGap); x += width[k.id]!! }
    }
    val rx = root.x; val ry = root.y
    place(root, 0f, ry)
    val dx = rx - root.x
    for (id in width.keys) page.node(id)?.let { it.x += dx }
}

/** Racine de l'arbre contenant [id] (remonte les arêtes entrantes). */
fun treeRoot(page: NotePage, id: String): String {
    var cur = id
    val seen = HashSet<String>()
    while (seen.add(cur)) {
        val parent = page.edges.firstOrNull { it.to == cur && it.from != cur }?.from ?: return cur
        cur = parent
    }
    return cur
}
