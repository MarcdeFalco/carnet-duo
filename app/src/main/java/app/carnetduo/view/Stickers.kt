package app.carnetduo.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.carnetduo.data.GEdge
import app.carnetduo.data.GNode
import app.carnetduo.data.InkItem
import app.carnetduo.data.NoteImage
import app.carnetduo.data.Plot
import app.carnetduo.data.Shape
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class StickerInfo(val id: String, val name: String, val created: Long, val preview: File)

/** Bibliothèque de stickers, commune à tous les cahiers : un dossier par sticker. */
object Stickers {
    private fun root(ctx: Context) = File(ctx.filesDir, "stickers").apply { mkdirs() }
    private fun dir(ctx: Context, id: String) = File(root(ctx), id)

    fun list(ctx: Context): List<StickerInfo> = root(ctx).listFiles().orEmpty().mapNotNull { d ->
        runCatching {
            val o = JSONObject(File(d, "sticker.json").readText())
            StickerInfo(d.name, o.optString("name", "Sticker"), o.optLong("created"), File(d, "preview.png"))
        }.getOrNull()
    }.sortedByDescending { it.created }

    /** Enregistre le contenu [c], recalé pour que son coin haut-gauche soit en (0, 0). */
    fun save(ctx: Context, c: Clip, name: String, preview: Bitmap): String {
        val id = newId()
        val d = dir(ctx, id).apply { mkdirs() }
        val b = lassoBounds(Lasso(0, c.strokes.toMutableList(), c.shapes.toMutableList(), c.images.map { it.first }.toMutableList(), c.nodes.toMutableList(), c.plots.toMutableList()))
        val dx = -b.left; val dy = -b.top
        val imgs = JSONArray()
        File(d, "images").mkdirs()
        for ((im, bmp) in c.images) {
            val iid = newId()
            File(d, "images/$iid.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            imgs.put(im.dup(iid).also { it.x += dx; it.y += dy }.toJson())
        }
        val o = JSONObject()
            .put("name", name).put("created", System.currentTimeMillis())
            .put("strokes", JSONArray().apply { c.strokes.forEach { put(translated(it, dx, dy).toJson()) } })
            .put("shapes", JSONArray().apply { c.shapes.forEach { s -> put(s.dup().also { translate(it, dx, dy) }.toJson()) } })
            .put("nodes", JSONArray().apply { c.nodes.forEach { n -> put(n.copy().also { it.x += dx; it.y += dy }.toJson()) } })
            .put("edges", JSONArray().apply { c.edges.forEach { put(it.toJson()) } })
            .put("plots", JSONArray().apply { c.plots.forEach { p -> put(p.dup().also { it.x += dx; it.y += dy }.toJson()) } })
            .put("images", imgs)
        File(d, "sticker.json").writeText(o.toString())
        File(d, "preview.png").outputStream().use { preview.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return id
    }

    fun load(ctx: Context, id: String): Clip? = runCatching {
        val d = dir(ctx, id)
        val o = JSONObject(File(d, "sticker.json").readText())
        fun arr(k: String) = o.optJSONArray(k) ?: JSONArray()
        val sa = arr("strokes"); val ha = arr("shapes"); val na = arr("nodes"); val ea = arr("edges"); val pa = arr("plots"); val ia = arr("images")
        val images = (0 until ia.length()).mapNotNull { i ->
            val im = NoteImage.fromJson(ia.getJSONObject(i))
            BitmapFactory.decodeFile(File(d, "images/${im.id}.png").path)?.let { im to it }
        }
        Clip(
            List(sa.length()) { InkItem.fromJson(sa.getJSONObject(it)) },
            List(ha.length()) { Shape.fromJson(ha.getJSONObject(it)) },
            images,
            List(na.length()) { GNode.fromJson(na.getJSONObject(it)) },
            List(ea.length()) { GEdge.fromJson(ea.getJSONObject(it)) },
            "sticker", -1,
            List(pa.length()) { Plot.fromJson(pa.getJSONObject(it)) },
        )
    }.getOrNull()

    fun rename(ctx: Context, id: String, name: String) {
        val f = File(dir(ctx, id), "sticker.json")
        runCatching { f.writeText(JSONObject(f.readText()).put("name", name).toString()) }
    }

    fun delete(ctx: Context, id: String) { dir(ctx, id).deleteRecursively() }
}
