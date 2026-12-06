package app.carnetduo.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import app.carnetduo.data.InkItem
import app.carnetduo.data.Layout
import app.carnetduo.data.NOTE_ASPECT
import app.carnetduo.data.NoteImage
import app.carnetduo.data.NotePage
import app.carnetduo.data.Notebook
import app.carnetduo.data.PAGE_W
import app.carnetduo.data.Paper
import app.carnetduo.data.Pen
import app.carnetduo.data.Shape
import app.carnetduo.data.ShapeKind
import app.carnetduo.data.Store
import app.carnetduo.data.makeBrush
import java.util.UUID
import java.util.concurrent.Executors

enum class Tool { PEN, HIGHLIGHTER, SHAPE, ERASER, SNIP, SELECT }

val PEN_COLORS = intArrayOf(0xFF1B1F3B.toInt(), 0xFF2457C5.toInt(), 0xFFC62F2F.toInt(), 0xFF1D8A4C.toInt(), 0xFF8A3FC4.toInt())
val HL_COLORS = intArrayOf(0x80FFE14D.toInt(), 0x807EE08A.toInt(), 0x807CC8FF.toInt(), 0x80FF9CCF.toInt(), 0x80FFB35C.toInt())
val PEN_SIZES = floatArrayOf(1.4f, 2.2f, 3.2f, 4.5f, 6.5f, 9f, 13f)
val HL_SIZES = floatArrayOf(8f, 12f, 16f, 22f, 30f, 40f, 52f)

/** État d'un cahier ouvert : outils, annuler/rétablir, sauvegarde, captures. */
class Workspace(val context: Context, val store: Store, val nb: Notebook) {
    var tool by mutableStateOf(Tool.PEN)
    var penColor by mutableIntStateOf(0)
    var hlColor by mutableIntStateOf(0)
    var width by mutableIntStateOf(2)
    var shapeKind by mutableStateOf(ShapeKind.ARROW)
    var dashed by mutableStateOf(false)
    var selectedShape by mutableStateOf<Pair<Int, Shape>?>(null)
    var draftPoly by mutableStateOf<Pair<Int, Shape>?>(null)
    var pdfPageMode by mutableStateOf(nb.meta.pdfPageMode)
    var pdfPage by mutableIntStateOf(0)
    var recognizeShapes by mutableStateOf(true)

    fun setPdfPageModeOn(on: Boolean) {
        val keep = pdfView.centerPage()
        pdfPageMode = on; nb.meta.pdfPageMode = on; saveMeta()
        pdfView.relayoutPages()
        pdfView.post { pdfView.scrollToPage(keep) }
    }
    var canUndo by mutableStateOf(false)
    var canRedo by mutableStateOf(false)
    var selected by mutableStateOf<Pair<Int, NoteImage>?>(null)
    var layout by mutableStateOf(nb.meta.layout)
    var split by mutableFloatStateOf(nb.meta.split)
    var message by mutableStateOf<String?>(null)
    var hasPdf by mutableStateOf(nb.meta.hasPdf)
    var title by mutableStateOf(nb.meta.title)
    var paper by mutableStateOf(nb.meta.paper)

    var pdf: PdfSource? = null
        private set
    val renderer: CanvasStrokeRenderer = CanvasStrokeRenderer.create()

    /**
     * Dessine un trait Ink avec la transformation page → écran [m].
     * Le renderer n'applique pas lui-même [m] au canevas : il faut l'y concaténer.
     */
    fun drawInk(c: Canvas, stroke: androidx.ink.strokes.Stroke, m: Matrix) {
        c.save()
        c.concat(m)
        renderer.draw(c, stroke, m)
        c.restore()
    }
    val pdfView = DocumentView(context, this, isPdf = true)
    val notesView = DocumentView(context, this, isPdf = false)

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val images = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    init {
        if (nb.meta.hasPdf) openPdf()
        if (!hasPdf) layout = Layout.NOTES
    }

    private fun openPdf() {
        pdf?.close()
        pdf = runCatching { PdfSource(store.pdfFile(nb.meta.id)) }.getOrElse {
            message = "PDF illisible : ${it.message}"; null
        }
        pdfView.relayoutPages()
    }

    fun attachPdf(uri: Uri) {
        if (!store.importPdf(nb.meta.id, uri)) { message = "Impossible de lire ce PDF"; return }
        nb.pdfAnnots.clear()
        nb.meta.hasPdf = true
        hasPdf = true
        clearHistory()
        openPdf()
        setLayoutMode(Layout.SPLIT)
        save()
    }

    // ------------------------------------------------------------ outils
    fun currentPen() = if (tool == Tool.HIGHLIGHTER) Pen.HIGHLIGHTER else Pen.PEN
    fun brushFor(pen: Pen) = when (pen) {
        Pen.PEN -> makeBrush(pen, PEN_COLORS[penColor], PEN_SIZES[width])
        Pen.HIGHLIGHTER -> makeBrush(pen, HL_COLORS[hlColor], HL_SIZES[width])
    }

    fun selectTool(t: Tool) {
        finishPolygon()
        tool = t
        if (t != Tool.SELECT) select(null)
        if (t != Tool.SELECT && t != Tool.SHAPE) selectShape(null)
        if (t == Tool.SNIP) message = "Encadre au stylet une zone du PDF : elle sera copiée dans tes notes avec un lien vers la page."
    }

    fun select(sel: Pair<Int, NoteImage>?) {
        selected = sel
        if (sel != null) selectedShape = null
        notesView.invalidatePages()
    }

    // ------------------------------------------------------------ formes
    fun shapeColor() = PEN_COLORS[penColor]
    fun shapeWidth() = PEN_SIZES[width]

    fun selectShape(sel: Pair<Int, Shape>?) {
        selectedShape = sel
        if (sel != null) selected = null
        notesView.invalidatePages()
    }

    fun addShape(page: Int, sh: Shape) {
        val list = nb.pages[page].shapes
        list.add(sh)
        push(Act(undo = { list.remove(sh); if (selectedShape?.second === sh) selectedShape = null }, redo = { list.add(sh) }))
        if (page == nb.pages.lastIndex) addNotePage()
        notesView.invalidatePages()
    }

    fun removeShapes(page: Int, removed: List<Pair<Shape, Int>>) {
        if (removed.isEmpty()) return
        val list = nb.pages[page].shapes
        push(Act(
            undo = { removed.sortedBy { it.second }.forEach { (s0, i) -> list.add(i.coerceAtMost(list.size), s0) } },
            redo = { removed.forEach { list.remove(it.first) } },
        ))
    }

    /** Enregistre une modification de forme (points avant / après) pour annuler. */
    fun shapeEdited(sh: Shape, before: List<FloatArray>) {
        val after = sh.copyPts()
        if (before.size == after.size && before.indices.all { before[it].contentEquals(after[it]) }) return
        push(Act(undo = { sh.setPts(before) }, redo = { sh.setPts(after) }))
    }

    private fun styleChanged(sh: Shape, color: Int, w: Float, dash: Boolean) {
        val c0 = sh.color; val w0 = sh.width; val d0 = sh.dashed
        if (c0 == color && w0 == w && d0 == dash) return
        sh.color = color; sh.width = w; sh.dashed = dash
        push(Act(undo = { sh.color = c0; sh.width = w0; sh.dashed = d0 }, redo = { sh.color = color; sh.width = w; sh.dashed = dash }))
        notesView.invalidatePages()
    }

    fun setPenColorIdx(i: Int) {
        penColor = i
        selectedShape?.second?.let { styleChanged(it, PEN_COLORS[i], it.width, it.dashed) }
    }
    fun setWidthIdx(i: Int) {
        width = i
        selectedShape?.second?.let { styleChanged(it, it.color, PEN_SIZES[i], it.dashed) }
    }
    fun toggleDashed() {
        dashed = !dashed
        selectedShape?.second?.let { styleChanged(it, it.color, it.width, dashed) }
    }

    /** Termine le polygone en cours (au moins 3 sommets), sinon l'abandonne. */
    fun finishPolygon() {
        val (page, sh) = draftPoly ?: return
        draftPoly = null
        if (sh.pts.size >= 3) addShape(page, sh)
        notesView.invalidatePages()
    }

    fun setLayoutMode(l: Layout) {
        layout = if (!hasPdf) Layout.NOTES else l
        nb.meta.layout = layout
        saveMeta()
    }

    fun setSplitRatio(r: Float) { split = r.coerceIn(0.2f, 0.8f); nb.meta.split = split }

    // ------------------------------------------------------------ annuler / rétablir
    class Act(val undo: () -> Unit, val redo: () -> Unit)
    private val undoStack = ArrayDeque<Act>()
    private val redoStack = ArrayDeque<Act>()

    fun push(a: Act) {
        undoStack.addLast(a)
        if (undoStack.size > 300) undoStack.removeFirst()
        redoStack.clear()
        refreshHistory(); save()
    }
    fun undo() { val a = undoStack.removeLastOrNull() ?: return; a.undo(); redoStack.addLast(a); refreshHistory(); refreshAll(); save() }
    fun redo() { val a = redoStack.removeLastOrNull() ?: return; a.redo(); undoStack.addLast(a); refreshHistory(); refreshAll(); save() }
    private fun clearHistory() { undoStack.clear(); redoStack.clear(); refreshHistory() }
    private fun refreshHistory() { canUndo = undoStack.isNotEmpty(); canRedo = redoStack.isNotEmpty() }
    fun refreshAll() { pdfView.invalidatePages(); notesView.invalidatePages() }

    // ------------------------------------------------------------ traits
    fun strokesOf(isPdf: Boolean, page: Int): MutableList<InkItem> =
        if (isPdf) nb.annots(page) else nb.pages[page].strokes

    fun addStroke(isPdf: Boolean, page: Int, item: InkItem) {
        val list = strokesOf(isPdf, page)
        list.add(item)
        push(Act(undo = { list.remove(item) }, redo = { list.add(item) }))
        if (!isPdf && page == nb.pages.lastIndex) addNotePage()
    }

    fun removeStrokes(isPdf: Boolean, page: Int, removed: List<Pair<InkItem, Int>>) {
        if (removed.isEmpty()) return
        val list = strokesOf(isPdf, page)
        push(Act(
            undo = { removed.sortedBy { it.second }.forEach { (it0, i) -> list.add(i.coerceAtMost(list.size), it0) } },
            redo = { removed.forEach { list.remove(it.first) } },
        ))
    }

    fun addNotePage() {
        nb.pages.add(NotePage(paper))
        notesView.relayoutPages()
        save()
    }

    fun setDefaultPaper(p: Paper) { paper = p; nb.meta.paper = p; saveMeta() }

    // ------------------------------------------------------------ captures
    fun image(id: String): Bitmap? = images.get(id) ?: run {
        val f = store.imageFile(nb.meta.id, id)
        if (!f.exists()) null else BitmapFactory.decodeFile(f.path)?.also { images.put(id, it) }
    }

    /** Copie la zone [r] (unités de page) de la page PDF [page] dans les notes. */
    fun makeSnip(page: Int, r: RectF) {
        val src = pdf ?: return
        if (r.width() < 15f || r.height() < 10f) return
        val outW = (r.width() * 2.2f).toInt().coerceIn(300, 1800)
        io.execute {
            val bmp = src.renderRegion(page, r.left / PAGE_W, r.top / PAGE_W, r.width() / PAGE_W, r.height() / PAGE_W, outW) ?: return@execute
            main.post { finishSnip(page, r, bmp) }
        }
    }

    private fun finishSnip(page: Int, r: RectF, bmp: Bitmap) {
        // Ajoute les annotations du PDF sur la capture
        val k = bmp.width / r.width()
        val m = Matrix().apply { setTranslate(-r.left, -r.top); postScale(k, k) }
        val c = Canvas(bmp)
        val list = nb.annots(page)
        list.filter { it.pen == Pen.HIGHLIGHTER }.forEach { drawInk(c, it.stroke, m) }
        list.filter { it.pen == Pen.PEN }.forEach { drawInk(c, it.stroke, m) }

        val id = UUID.randomUUID().toString().take(10)
        images.put(id, bmp)
        io.execute { store.saveImage(nb.meta.id, id, bmp) }

        if (layout != Layout.SPLIT) setLayoutMode(Layout.SPLIT)
        val target = notesView.centerPage().coerceIn(0, nb.pages.lastIndex)
        val pageH = PAGE_W * NOTE_ASPECT
        val w = r.width().coerceIn(250f, 860f)
        val h = w * r.height() / r.width()
        val y = (notesView.visibleTopInPage(target) + 40f).coerceIn(20f, (pageH - h - 20f).coerceAtLeast(20f))
        val img = NoteImage(id, 70f, y, w, h, page)
        val imgs = nb.pages[target].images
        imgs.add(img)
        push(Act(undo = { imgs.remove(img); if (selected?.second == img) selected = null }, redo = { imgs.add(img) }))
        notesView.invalidatePages()
        message = "Capture ajoutée. Touche-la du doigt pour revenir à la page ${page + 1} du PDF."
    }

    fun followLink(img: NoteImage) {
        if (!hasPdf) return
        if (layout == Layout.NOTES) setLayoutMode(Layout.SPLIT)
        pdfView.post { pdfView.scrollToPage(img.linkPage) }
    }

    fun moveImage(img: NoteImage, from: RectF) {
        val to = RectF(img.x, img.y, img.x + img.w, img.y + img.h)
        if (to == from) return
        push(Act(
            undo = { img.x = from.left; img.y = from.top; img.w = from.width(); img.h = from.height() },
            redo = { img.x = to.left; img.y = to.top; img.w = to.width(); img.h = to.height() },
        ))
    }

    fun deleteSelected() {
        selectedShape?.let { (page, sh) ->
            val list = nb.pages[page].shapes
            val i = list.indexOf(sh)
            if (i >= 0) {
                list.removeAt(i)
                push(Act(undo = { list.add(i.coerceAtMost(list.size), sh) }, redo = { list.remove(sh) }))
            }
            selectShape(null)
            return
        }
        val (page, img) = selected ?: return
        val imgs = nb.pages[page].images
        val i = imgs.indexOf(img)
        if (i < 0) return
        imgs.removeAt(i)
        select(null)
        push(Act(undo = { imgs.add(i.coerceAtMost(imgs.size), img) }, redo = { imgs.remove(img) }))
        notesView.invalidatePages()
    }

    // ------------------------------------------------------------ export PDF des notes
    fun exportNotes(uri: Uri) {
        val pages = nb.pages.filterIndexed { i, p -> !p.isEmpty || i == 0 }
        val doc = PdfDocument()
        val W = 1240; val H = (W * NOTE_ASPECT).toInt()
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        try {
            pages.forEachIndexed { n, p ->
                renderNotePage(Canvas(bmp), p, W.toFloat())
                val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, n + 1).create())
                page.canvas.drawBitmap(bmp, null, RectF(0f, 0f, 595f, 842f), null)
                doc.finishPage(page)
            }
            context.contentResolver.openOutputStream(uri)!!.use { doc.writeTo(it) }
            message = "Notes exportées (${pages.size} page(s))."
        } catch (e: Exception) {
            message = "Échec de l'export : ${e.message}"
        } finally {
            doc.close(); bmp.recycle()
        }
    }

    fun renderNotePage(c: Canvas, p: NotePage, widthPx: Float) {
        val k = widthPx / PAGE_W
        drawPaper(c, p.paper, RectF(0f, 0f, widthPx, widthPx * NOTE_ASPECT))
        for (im in p.images) image(im.id)?.let { c.drawBitmap(it, null, RectF(im.x * k, im.y * k, (im.x + im.w) * k, (im.y + im.h) * k), null) }
        val m = Matrix().apply { setScale(k, k) }
        p.strokes.filter { it.pen == Pen.HIGHLIGHTER }.forEach { drawInk(c, it.stroke, m) }
        p.strokes.filter { it.pen == Pen.PEN }.forEach { drawInk(c, it.stroke, m) }
        p.shapes.forEach { drawShape(c, it, m) }
    }

    // ------------------------------------------------------------ sauvegarde
    private val saveRunnable = Runnable { saveNow() }
    fun save() { main.removeCallbacks(saveRunnable); main.postDelayed(saveRunnable, 800) }
    fun saveMeta() {
        nb.meta.updated = System.currentTimeMillis()
        val meta = nb.meta
        io.execute { store.saveMeta(meta) }
    }
    fun saveNow() {
        main.removeCallbacks(saveRunnable)
        nb.meta.updated = System.currentTimeMillis()
        nb.meta.pageCount = nb.pages.count { !it.isEmpty }.coerceAtLeast(1)
        val json = nb.contentJson().toString()
        val metaJson = nb.meta
        io.execute { store.saveContent(metaJson.id, json); store.saveMeta(metaJson) }
    }

    fun rename(t: String) { title = t; nb.meta.title = t; saveMeta() }

    fun close() {
        saveNow()
        io.shutdown()
        pdf?.close()
    }
}
