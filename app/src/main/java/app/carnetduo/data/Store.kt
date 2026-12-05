package app.carnetduo.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Stockage local : un dossier par cahier (meta.json, content.json, source.pdf, images/). */
class Store(context: Context) {
    private val root = File(context.filesDir, "notebooks").apply { mkdirs() }
    private val resolver = context.contentResolver

    fun dir(id: String) = File(root, id)
    fun pdfFile(id: String) = File(dir(id), "source.pdf")
    fun imageFile(id: String, imageId: String) = File(dir(id), "images/$imageId.png")

    fun list(): List<NotebookMeta> = root.listFiles().orEmpty().mapNotNull { d ->
        runCatching { NotebookMeta.fromJson(JSONObject(File(d, "meta.json").readText())) }.getOrNull()
    }.sortedByDescending { it.updated }

    fun create(title: String, subject: String, paper: Paper, pdf: Uri?): NotebookMeta {
        val id = UUID.randomUUID().toString().take(12)
        dir(id).mkdirs()
        val now = System.currentTimeMillis()
        val meta = NotebookMeta(id, title, subject, now, now, false, paper, Layout.NOTES, 0.5f, 1)
        if (pdf != null && importPdf(id, pdf)) { meta.hasPdf = true; meta.layout = Layout.SPLIT }
        saveMeta(meta)
        return meta
    }

    fun importPdf(id: String, uri: Uri): Boolean = runCatching {
        resolver.openInputStream(uri)!!.use { input ->
            val tmp = File(dir(id), "source.pdf.tmp")
            tmp.outputStream().use { input.copyTo(it) }
            tmp.renameTo(pdfFile(id))
        }
    }.isSuccess

    fun load(id: String): Notebook? {
        val meta = runCatching { NotebookMeta.fromJson(JSONObject(File(dir(id), "meta.json").readText())) }.getOrNull() ?: return null
        val content = File(dir(id), "content.json").takeIf { it.exists() }?.let { JSONObject(it.readText()) }
        return Notebook.fromJson(meta, content)
    }

    @Synchronized
    fun saveMeta(meta: NotebookMeta) = atomicWrite(File(dir(meta.id), "meta.json"), meta.toJson().toString())

    @Synchronized
    fun saveContent(id: String, json: String) = atomicWrite(File(dir(id), "content.json"), json)

    fun saveImage(id: String, imageId: String, bmp: Bitmap) {
        val f = imageFile(id, imageId)
        f.parentFile?.mkdirs()
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun delete(id: String) { dir(id).deleteRecursively() }

    private fun atomicWrite(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(f)
    }
}
