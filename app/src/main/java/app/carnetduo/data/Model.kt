package app.carnetduo.data

import android.graphics.Color
import android.util.Base64
import androidx.ink.brush.Brush
import androidx.ink.brush.BrushFamily
import androidx.ink.brush.StockBrushes
import androidx.ink.storage.decode
import androidx.ink.storage.encode
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInputBatch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Unités : une page fait 1000 unités de large ; la hauteur dépend du format. */
const val PAGE_W = 1000f
const val NOTE_ASPECT = 1.41421356f

enum class Pen { PEN, HIGHLIGHTER }

fun familyOf(p: Pen): BrushFamily = when (p) {
    Pen.PEN -> StockBrushes.pressurePen()
    Pen.HIGHLIGHTER -> StockBrushes.highlighter()
}

fun makeBrush(p: Pen, argb: Int, size: Float): Brush =
    Brush.createWithColorLong(
        family = familyOf(p),
        colorLong = Color.pack(argb),
        size = size,
        epsilon = 0.08f,
    )

/** Un trait : le Stroke de Jetpack Ink + une polyligne simplifiée (pour la gomme). */
class InkItem(val pen: Pen, val stroke: Stroke, val poly: FloatArray) {
    val halfWidth get() = stroke.brush.size / 2f

    fun hit(x: Float, y: Float, r: Float): Boolean {
        val rr = r + halfWidth
        if (poly.size < 4) return poly.size >= 2 && hypot(poly[0] - x, poly[1] - y) < rr
        var i = 2
        while (i < poly.size) {
            if (segDist(x, y, poly[i - 2], poly[i - 1], poly[i], poly[i + 1]) < rr) return true
            i += 2
        }
        return false
    }

    fun toJson(): JSONObject {
        val bytes = ByteArrayOutputStream().use { stroke.inputs.encode(it); it.toByteArray() }
        val p = JSONArray()
        for (v in poly) p.put((v * 10).toInt())
        return JSONObject()
            .put("pen", pen.name)
            .put("color", stroke.brush.colorLong)
            .put("size", stroke.brush.size.toDouble())
            .put("in", Base64.encodeToString(bytes, Base64.NO_WRAP))
            .put("poly", p)
    }

    companion object {
        fun fromJson(o: JSONObject): InkItem {
            val pen = Pen.valueOf(o.getString("pen"))
            val brush = Brush.createWithColorLong(
                family = familyOf(pen),
                colorLong = o.getLong("color"),
                size = o.getDouble("size").toFloat(),
                epsilon = 0.08f,
            )
            val bytes = Base64.decode(o.getString("in"), Base64.NO_WRAP)
            val inputs = ByteArrayInputStream(bytes).use { StrokeInputBatch.decode(it) }
            val pa = o.getJSONArray("poly")
            val poly = FloatArray(pa.length()) { pa.getInt(it) / 10f }
            return InkItem(pen, Stroke(brush, inputs), poly)
        }
    }
}

private fun hypot(a: Float, b: Float) = kotlin.math.sqrt(a * a + b * b)
private fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax; val dy = by - ay
    val l = dx * dx + dy * dy
    var t = if (l > 0f) ((px - ax) * dx + (py - ay) * dy) / l else 0f
    t = t.coerceIn(0f, 1f)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}

/** Capture d'une zone du PDF collée dans les notes, avec lien vers sa page. */
class NoteImage(val id: String, var x: Float, var y: Float, var w: Float, var h: Float, val linkPage: Int) {
    fun contains(px: Float, py: Float) = px in x..(x + w) && py in y..(y + h)
    fun toJson() = JSONObject().put("id", id).put("x", x.toDouble()).put("y", y.toDouble())
        .put("w", w.toDouble()).put("h", h.toDouble()).put("link", linkPage)

    companion object {
        fun fromJson(o: JSONObject) = NoteImage(
            o.getString("id"), o.getDouble("x").toFloat(), o.getDouble("y").toFloat(),
            o.getDouble("w").toFloat(), o.getDouble("h").toFloat(), o.getInt("link"),
        )
    }
}

class NotePage(
    var paper: Paper,
    val strokes: MutableList<InkItem> = mutableListOf(),
    val images: MutableList<NoteImage> = mutableListOf(),
    val shapes: MutableList<Shape> = mutableListOf(),
) {
    val isEmpty get() = strokes.isEmpty() && images.isEmpty() && shapes.isEmpty()
}

/** Formes vectorielles modifiables (schémas). */
enum class ShapeKind(val label: String, val glyph: String) {
    LINE("Segment", "╱"), ARROW("Flèche", "→"), DOUBLE_ARROW("Double flèche", "↔"),
    RECT("Rectangle", "▭"), ELLIPSE("Ellipse / cercle", "◯"), POLYGON("Polygone", "⬠"), SPRING("Ressort", "⌇"),
}

class Shape(
    val kind: ShapeKind,
    val pts: MutableList<FloatArray>,
    var color: Int,
    var width: Float,
    var dashed: Boolean = false,
) {
    fun copyPts(): List<FloatArray> = pts.map { it.copyOf() }
    fun setPts(src: List<FloatArray>) { pts.clear(); src.forEach { pts.add(it.copyOf()) } }

    /** Pour rectangle/ellipse : pts[0] = coin haut-gauche, pts[1] = coin bas-droit. */
    fun normalize() {
        if (kind == ShapeKind.RECT || kind == ShapeKind.ELLIPSE) {
            val a = pts[0]; val b = pts[1]
            val x0 = minOf(a[0], b[0]); val x1 = maxOf(a[0], b[0])
            val y0 = minOf(a[1], b[1]); val y1 = maxOf(a[1], b[1])
            a[0] = x0; a[1] = y0; b[0] = x1; b[1] = y1
        }
    }

    fun toJson(): JSONObject {
        val a = JSONArray()
        for (p in pts) { a.put(p[0].toDouble()); a.put(p[1].toDouble()) }
        return JSONObject().put("kind", kind.name).put("pts", a).put("color", color)
            .put("width", width.toDouble()).put("dashed", dashed)
    }

    companion object {
        fun fromJson(o: JSONObject): Shape {
            val a = o.getJSONArray("pts")
            val pts = MutableList(a.length() / 2) { floatArrayOf(a.getDouble(2 * it).toFloat(), a.getDouble(2 * it + 1).toFloat()) }
            return Shape(ShapeKind.valueOf(o.getString("kind")), pts, o.getInt("color"), o.getDouble("width").toFloat(), o.optBoolean("dashed"))
        }
    }
}

enum class Paper(val label: String) { GRID("Quadrillage 5 mm"), SEYES("Seyès"), LINES("Lignes"), DOTS("Pointillés"), BLANK("Blanc") }

enum class Layout { PDF, SPLIT, NOTES }

class NotebookMeta(
    val id: String,
    var title: String,
    var subject: String,
    val created: Long,
    var updated: Long,
    var hasPdf: Boolean,
    var paper: Paper,
    var layout: Layout,
    var split: Float,
    var pageCount: Int,
    var pdfPageMode: Boolean = true,
) {
    fun toJson() = JSONObject().put("id", id).put("title", title).put("subject", subject)
        .put("created", created).put("updated", updated).put("hasPdf", hasPdf).put("paper", paper.name)
        .put("layout", layout.name).put("split", split.toDouble()).put("pageCount", pageCount).put("pdfPageMode", pdfPageMode)

    companion object {
        fun fromJson(o: JSONObject) = NotebookMeta(
            o.getString("id"), o.getString("title"), o.optString("subject"), o.getLong("created"),
            o.getLong("updated"), o.getBoolean("hasPdf"), Paper.valueOf(o.optString("paper", "GRID")),
            Layout.valueOf(o.optString("layout", "NOTES")), o.optDouble("split", 0.5).toFloat(), o.optInt("pageCount", 1),
            o.optBoolean("pdfPageMode", true),
        )
    }
}

class Notebook(val meta: NotebookMeta, val pages: MutableList<NotePage>, val pdfAnnots: MutableMap<Int, MutableList<InkItem>>) {
    fun annots(page: Int) = pdfAnnots.getOrPut(page) { mutableListOf() }

    fun contentJson(): JSONObject {
        val pa = JSONArray()
        for (p in pages) {
            pa.put(JSONObject().put("paper", p.paper.name)
                .put("strokes", JSONArray().apply { p.strokes.forEach { put(it.toJson()) } })
                .put("images", JSONArray().apply { p.images.forEach { put(it.toJson()) } })
                .put("shapes", JSONArray().apply { p.shapes.forEach { put(it.toJson()) } }))
        }
        val an = JSONObject()
        for ((k, v) in pdfAnnots) if (v.isNotEmpty()) an.put(k.toString(), JSONArray().apply { v.forEach { put(it.toJson()) } })
        return JSONObject().put("pages", pa).put("pdfAnnots", an)
    }

    companion object {
        fun fromJson(meta: NotebookMeta, o: JSONObject?): Notebook {
            if (o == null) return Notebook(meta, mutableListOf(NotePage(meta.paper)), mutableMapOf())
            val pages = mutableListOf<NotePage>()
            val pa = o.getJSONArray("pages")
            for (i in 0 until pa.length()) {
                val p = pa.getJSONObject(i)
                val sa = p.getJSONArray("strokes"); val ia = p.getJSONArray("images")
                val ha = p.optJSONArray("shapes") ?: JSONArray()
                pages += NotePage(
                    Paper.valueOf(p.optString("paper", "GRID")),
                    MutableList(sa.length()) { InkItem.fromJson(sa.getJSONObject(it)) },
                    MutableList(ia.length()) { NoteImage.fromJson(ia.getJSONObject(it)) },
                    MutableList(ha.length()) { Shape.fromJson(ha.getJSONObject(it)) },
                )
            }
            if (pages.isEmpty()) pages += NotePage(meta.paper)
            val annots = mutableMapOf<Int, MutableList<InkItem>>()
            val an = o.optJSONObject("pdfAnnots")
            if (an != null) for (k in an.keys()) {
                val arr = an.getJSONArray(k)
                annots[k.toInt()] = MutableList(arr.length()) { InkItem.fromJson(arr.getJSONObject(it)) }
            }
            return Notebook(meta, pages, annots)
        }
    }
}
