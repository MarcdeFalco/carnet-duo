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
import app.carnetduo.data.Anchored
import app.carnetduo.data.GEdge
import app.carnetduo.data.GNode
import app.carnetduo.data.Shape
import app.carnetduo.data.ShapeKind
import app.carnetduo.data.Store
import app.carnetduo.data.makeBrush
import java.util.UUID
import java.util.concurrent.Executors

enum class Tool { PEN, HIGHLIGHTER, SHAPE, GRAPH, ERASER, SNIP, SELECT }

val PEN_COLORS = intArrayOf(0xFF1B1F3B.toInt(), 0xFF2457C5.toInt(), 0xFFC62F2F.toInt(), 0xFF1D8A4C.toInt(), 0xFF8A3FC4.toInt())
val HL_COLORS = intArrayOf(0x55FFD400.toInt(), 0x5532D74B.toInt(), 0x5530A8FF.toInt(), 0x55FF4FA3.toInt(), 0x55FF8A00.toInt())
/** Palettes du mode encre électronique : des gris bien distincts une fois affichés. */
val PEN_COLORS_EINK = intArrayOf(0xFF000000.toInt(), 0xFF3C3C3C.toInt(), 0xFF6E6E6E.toInt(), 0xFF9C9C9C.toInt())
val HL_COLORS_EINK = intArrayOf(0x66A8A8A8, 0x55707070)
fun penPalette() = if (app.carnetduo.Prefs.eInk) PEN_COLORS_EINK else PEN_COLORS
fun hlPalette() = if (app.carnetduo.Prefs.eInk) HL_COLORS_EINK else HL_COLORS
val PEN_SIZES = floatArrayOf(1.4f, 2.2f, 3.2f, 4.5f, 6.5f, 9f, 13f)
val ERASER_R = floatArrayOf(6f, 14f, 30f)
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
    var graphKind by mutableStateOf(GraphKind.GRAPH)
    var selNode by mutableStateOf<Pair<Int, String>?>(null)
    var selEdge by mutableStateOf<Pair<Int, String>?>(null)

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
        Pen.PEN -> makeBrush(pen, penPalette().let { it[penColor.coerceIn(0, it.lastIndex)] }, PEN_SIZES[width])
        Pen.HIGHLIGHTER -> makeBrush(pen, hlPalette().let { it[hlColor.coerceIn(0, it.lastIndex)] }, HL_SIZES[width])
    }

    fun selectTool(t: Tool) {
        finishPolygon()
        tool = t
        if (t != Tool.SELECT) select(null)
        if (t != Tool.SELECT && t != Tool.SHAPE) selectShape(null)
        if (t != Tool.GRAPH) { selNode = null; selEdge = null }
        if (t != Tool.SELECT) { lasso = null; selectedPlot = null }
        if (t == Tool.GRAPH) message = "Touche pour créer un nœud, glisse d'un nœud à un autre pour une arête (ou vers le vide pour un nouveau nœud). Écris les noms au stylo dans les nœuds."
        main.post { updateOnyx() }
        if (t == Tool.SELECT) message = "Entoure au stylet ce que tu veux déplacer, copier ou dupliquer."
        if (t == Tool.SNIP) message = "Encadre au stylet une zone du PDF : elle sera copiée dans tes notes avec un lien vers la page."
    }

    fun select(sel: Pair<Int, NoteImage>?) {
        selected = sel
        if (sel != null) selectedShape = null
        notesView.invalidatePages()
    }

    // ------------------------------------------------------------ formes
    fun shapeColor() = penPalette().let { it[penColor.coerceIn(0, it.lastIndex)] }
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
        updateOnyx()
        selectedShape?.second?.let { styleChanged(it, penPalette()[i], it.width, it.dashed) }
    }
    fun setWidthIdx(i: Int) {
        width = i
        updateOnyx()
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
        if (!isPdf && item.pen == Pen.PEN && tryAttachLabel(page, item)) return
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
        p.plots.forEach { drawPlot(c, it, m, app.carnetduo.Prefs.eInk, app.carnetduo.Prefs.handDrawn) }
        p.strokes.filter { it.pen == Pen.HIGHLIGHTER }.forEach { drawInk(c, it.stroke, m) }
        p.strokes.filter { it.pen == Pen.PEN }.forEach { drawInk(c, it.stroke, m) }
        p.shapes.forEach { drawShape(c, it, m) }
        drawGraph(c, p, m, { st, mm -> drawInk(c, st, mm) })
    }

    // ------------------------------------------------------------ diagrammes (graphe, arbre, automate)
    fun graphChanged(page: Int, before: Pair<List<GNode>, List<GEdge>>) {
        val pg = nb.pages[page]
        val after = pg.graphSnapshot()
        push(Act(undo = { pg.restoreGraph(before) }, redo = { pg.restoreGraph(after) }))
        if (page == nb.pages.lastIndex && pg.nodes.isNotEmpty()) addNotePage()
        notesView.invalidatePages()
    }

    private inline fun editGraph(page: Int, f: (NotePage) -> Unit) {
        val pg = nb.pages[page]
        val before = pg.graphSnapshot()
        f(pg)
        graphChanged(page, before)
    }

    fun selectedNode(): GNode? = selNode?.let { (p, id) -> nb.pages.getOrNull(p)?.node(id) }
    fun selectedEdge(): GEdge? = selEdge?.let { (p, id) -> nb.pages.getOrNull(p)?.edges?.firstOrNull { it.id == id } }
    var graphTick by mutableIntStateOf(0)
        private set
    private fun bump() { graphTick++ }

    fun toggleInitial() { val (p, _) = selNode ?: return; editGraph(p) { selectedNode()?.let { it.initial = !it.initial } }; bump() }
    fun toggleFinal() { val (p, _) = selNode ?: return; editGraph(p) { selectedNode()?.let { it.final = !it.final } }; bump() }
    fun resizeNode(k: Float) { val (p, _) = selNode ?: return; editGraph(p) { selectedNode()?.let { it.r = (it.r * k).coerceIn(18f, 120f) } } }
    fun toggleDirected() { val (p, _) = selEdge ?: return; editGraph(p) { selectedEdge()?.let { it.directed = !it.directed } }; bump() }
    fun layoutSelectedTree() {
        val (p, id) = selNode ?: return
        editGraph(p) { pg -> layoutTree(pg, treeRoot(pg, id)) }
    }
    fun deleteGraphSelection() {
        selNode?.let { (p, id) -> editGraph(p) { pg -> pg.nodes.removeAll { it.id == id }; pg.edges.removeAll { it.from == id || it.to == id } }; selNode = null; return }
        selEdge?.let { (p, id) -> editGraph(p) { pg -> pg.edges.removeAll { it.id == id } }; selEdge = null }
    }

    /** Rattache un trait écrit dans un nœud (ou près d'une étiquette d'arête) ; renvoie true si rattaché. */
    fun tryAttachLabel(page: Int, item: InkItem): Boolean {
        val pg = nb.pages[page]
        if (pg.nodes.isEmpty() || item.poly.size < 2) return false
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var i = 0
        while (i + 1 < item.poly.size) { minX = minOf(minX, item.poly[i]); maxX = maxOf(maxX, item.poly[i]); minY = minOf(minY, item.poly[i + 1]); maxY = maxOf(maxY, item.poly[i + 1]); i += 2 }
        val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
        val size = maxOf(maxX - minX, maxY - minY)
        val node = pg.nodes.lastOrNull { kotlin.math.hypot(it.x - cx, it.y - cy) < it.r * 1.1f && size < it.r * 3f }
        if (node != null) {
            editGraph(page) { node.label.add(Anchored(item, node.x, node.y)) }
            return true
        }
        for (e in pg.edges) {
            val a = pg.node(e.from) ?: continue; val b = pg.node(e.to) ?: continue
            val lp = edgeGeom(e, a, b).labelPt
            if (kotlin.math.hypot(lp[0] - cx, lp[1] - cy) < 50f && size < 160f) {
                editGraph(page) { e.label.add(Anchored(item, lp[0], lp[1])) }
                return true
            }
        }
        return false
    }

    // ------------------------------------------------------------ sauvegarde
    private val saveRunnable = Runnable { saveNow() }
    fun save() { main.removeCallbacks(saveRunnable); main.postDelayed(saveRunnable, 800) }
    fun saveMeta() {
        nb.meta.updated = System.currentTimeMillis()
        val meta = nb.meta
        io.execute { store.saveMeta(meta) }
    }
    // ------------------------------------------------------------ gomme par zone
    var eraseArea by mutableStateOf(true)
    var eraserSize by mutableIntStateOf(1)
    fun eraserR() = ERASER_R[eraserSize]

    private fun dropSelections() { lasso = null; selected = null; selectedShape = null; selNode = null; selEdge = null; selectedPlot = null }

    // ------------------------------------------------------------ graphes de fonctions
    var selectedPlot by mutableStateOf<Pair<Int, app.carnetduo.data.Plot>?>(null)
    /** Graphe en cours d'édition dans la fenêtre (null = fenêtre fermée). */
    var plotDraft by mutableStateOf<app.carnetduo.data.Plot?>(null)
    private var plotDraftIsNew = false

    fun newPlot() {
        clearSelection()
        plotDraftIsNew = true
        plotDraft = app.carnetduo.data.Plot("", 0f, 0f, 560f, 400f, -5.0, 5.0, -5.0, 5.0, true, mutableListOf("sin(x)"))
    }
    fun editSelectedPlot() { val (_, p) = selectedPlot ?: return; plotDraftIsNew = false; plotDraft = p.dup() }

    fun applyPlot(d: app.carnetduo.data.Plot) {
        plotDraft = null
        if (plotDraftIsNew) {
            val page = notesView.centerPage().coerceIn(0, nb.pages.lastIndex)
            val pg = nb.pages[page]
            val before = pg.snap()
            val y = (notesView.visibleTopInPage(page) + 130f).coerceIn(20f, PAGE_W * NOTE_ASPECT - d.h - 20f)
            val p = d.dup(newId()).also { it.x = (PAGE_W - it.w) / 2; it.y = y }
            pg.plots.add(p)
            if (layout == Layout.PDF) setLayoutMode(Layout.SPLIT)
            selectTool(Tool.SELECT)
            selectedPlot = page to p
            pageChanged(page, before)
            message = "Graphe ajouté. Outil Sélection : glisse-le, tire le coin pour l'agrandir, « Modifier » pour changer les fonctions."
        } else {
            val (page, p) = selectedPlot ?: return
            val pg = nb.pages[page]
            val before = pg.snap()
            p.xmin = d.xmin; p.xmax = d.xmax; p.ymin = d.ymin; p.ymax = d.ymax; p.autoY = d.autoY; p.grid = d.grid
            p.exprs.clear(); p.exprs.addAll(d.exprs)
            pageChanged(page, before)
            selectedPlot = page to p
        }
    }

    fun deleteSelectedPlot() {
        val (page, p) = selectedPlot ?: return
        val pg = nb.pages[page]
        val before = pg.snap()
        pg.plots.remove(p)
        selectedPlot = null
        pageChanged(page, before)
    }

    /** Enregistre une modification quelconque d'une page de notes (annulable). */
    fun pageChanged(page: Int, before: PageSnap) {
        val pg = nb.pages[page]
        val after = pg.snap()
        push(Act(undo = { pg.restore(before); dropSelections() }, redo = { pg.restore(after); dropSelections() }))
        if (page == nb.pages.lastIndex && (pg.strokes.isNotEmpty() || pg.nodes.isNotEmpty())) addNotePage()
        notesView.invalidatePages()
    }

    fun annotsChanged(page: Int, before: List<InkItem>) {
        val list = nb.annots(page)
        val after = list.toList()
        push(Act(undo = { list.clear(); list.addAll(before) }, redo = { list.clear(); list.addAll(after) }))
    }

    // ------------------------------------------------------------ lasso, copier / coller
    var lasso by mutableStateOf<Lasso?>(null)

    private fun clipOf(l: Lasso): Clip {
        val pg = nb.pages[l.page]
        val ids = l.nodes.map { it.id }.toSet()
        return Clip(
            l.strokes.toList(), l.shapes.map { it.dup() },
            l.images.mapNotNull { im -> image(im.id)?.let { b -> im.dup() to b.copy(b.config ?: Bitmap.Config.ARGB_8888, false) } },
            l.nodes.map { it.copy() }, pg.edges.filter { it.from in ids && it.to in ids }.map { it.copy() },
            nb.meta.id, l.page, l.plots.map { it.dup() },
        )
    }

    fun copyLasso() { val l = lasso ?: return; Clipboard.clip = clipOf(l); message = "Copié. Utilise « Coller » dans ce cahier ou un autre." }
    fun cutLasso() { val l = lasso ?: return; Clipboard.clip = clipOf(l); deleteLasso(); message = "Coupé. Utilise « Coller » pour le replacer." }
    fun duplicateLasso() { val l = lasso ?: return; pasteClip(clipOf(l), l.page, 30f, 30f) }

    fun deleteLasso() {
        val l = lasso ?: return
        val pg = nb.pages[l.page]
        val before = pg.snap()
        pg.strokes.removeAll { s -> l.strokes.any { it === s } }
        pg.shapes.removeAll { s -> l.shapes.any { it === s } }
        pg.images.removeAll { s -> l.images.any { it === s } }
        val ids = l.nodes.map { it.id }.toSet()
        pg.nodes.removeAll { it.id in ids }; pg.edges.removeAll { it.from in ids || it.to in ids }
        pg.plots.removeAll { s -> l.plots.any { it === s } }
        lasso = null
        pageChanged(l.page, before)
    }

    fun moveLasso(dx: Float, dy: Float) {
        val l = lasso ?: return
        val pg = nb.pages[l.page]
        val before = pg.snap()
        for (i in l.strokes.indices) {
            val o = l.strokes[i]; val n = translated(o, dx, dy)
            val k = pg.strokes.indexOfFirst { it === o }
            if (k >= 0) pg.strokes[k] = n
            l.strokes[i] = n
        }
        l.shapes.forEach { translate(it, dx, dy) }
        l.images.forEach { it.x += dx; it.y += dy }
        l.nodes.forEach { it.x += dx; it.y += dy }
        l.plots.forEach { it.x += dx; it.y += dy }
        pageChanged(l.page, before)
        lasso = l
    }

    fun paste() {
        val c = Clipboard.clip ?: return
        val page = notesView.centerPage().coerceIn(0, nb.pages.lastIndex)
        if (c.sourceNb == nb.meta.id && c.sourcePage == page) { pasteClip(c, page, 30f, 30f); return }
        val b = lassoBounds(Lasso(page, c.strokes.toMutableList(), c.shapes.toMutableList(), c.images.map { it.first }.toMutableList(), c.nodes.toMutableList(), c.plots.toMutableList()))
        val top = notesView.visibleTopInPage(page)
        val dy = if (b.top < top || b.top > top + 700f) top + 60f - b.top else 0f
        pasteClip(c, page, 0f, dy)
    }

    private fun pasteClip(c: Clip, page: Int, dx: Float, dy: Float) {
        val pg = nb.pages[page]
        val before = pg.snap()
        val strokes = c.strokes.map { translated(it, dx, dy) }
        val shapes = c.shapes.map { it.dup().also { s -> translate(s, dx, dy) } }
        val imgs = c.images.map { (im, bmp) ->
            val id = newId()
            images.put(id, bmp)
            io.execute { store.saveImage(nb.meta.id, id, bmp) }
            im.dup(id).also { it.x += dx; it.y += dy }
        }
        val idMap = c.nodes.associate { it.id to newId() }
        val nodes = c.nodes.map { it.moved(idMap.getValue(it.id), dx, dy) }
        val edges = c.edges.map { it.relinked(newId(), idMap.getValue(it.from), idMap.getValue(it.to)) }
        val plots = c.plots.map { it.dup(newId()).also { p -> p.x += dx; p.y += dy } }
        pg.strokes.addAll(strokes); pg.shapes.addAll(shapes); pg.images.addAll(imgs); pg.nodes.addAll(nodes); pg.edges.addAll(edges); pg.plots.addAll(plots)
        if (tool != Tool.SELECT) selectTool(Tool.SELECT)
        lasso = Lasso(page, strokes.toMutableList(), shapes.toMutableList(), imgs.toMutableList(), nodes.toMutableList(), plots.toMutableList())
        pageChanged(page, before)
        message = "Collé : fais glisser le cadre au stylet pour le placer."
    }

    // ------------------------------------------------------------ stickers
    var stickersOpen by mutableStateOf(false)
    var stickerNaming by mutableStateOf(false)
    var stickerVersion by mutableIntStateOf(0)

    /** Aperçu d'un contenu copié (pour la bibliothèque de stickers). */
    fun renderClip(c: Clip, maxPx: Int = 360): Bitmap {
        val b = lassoBounds(Lasso(0, c.strokes.toMutableList(), c.shapes.toMutableList(), c.images.map { it.first }.toMutableList(), c.nodes.toMutableList(), c.plots.toMutableList()))
        val pad = 10f
        val bw = b.width() + 2 * pad; val bh = b.height() + 2 * pad
        val k = maxPx / maxOf(bw, bh, 1f)
        val bmp = Bitmap.createBitmap(maxOf(1, (bw * k).toInt()), maxOf(1, (bh * k).toInt()), Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(android.graphics.Color.WHITE)
        val m = Matrix().apply { setTranslate(pad - b.left, pad - b.top); postScale(k, k) }
        for ((im, ib) in c.images) { val r = RectF(im.x, im.y, im.x + im.w, im.y + im.h); m.mapRect(r); cv.drawBitmap(ib, null, r, null) }
        c.plots.forEach { drawPlot(cv, it, m, app.carnetduo.Prefs.eInk, app.carnetduo.Prefs.handDrawn) }
        c.strokes.filter { it.pen == Pen.HIGHLIGHTER }.forEach { drawInk(cv, it.stroke, m) }
        c.strokes.filter { it.pen == Pen.PEN }.forEach { drawInk(cv, it.stroke, m) }
        c.shapes.forEach { drawShape(cv, it, m) }
        if (c.nodes.isNotEmpty()) drawGraph(cv, NotePage(paper, nodes = c.nodes.toMutableList(), edges = c.edges.toMutableList()), m, { st, mm -> drawInk(cv, st, mm) })
        return bmp
    }

    fun saveLassoAsSticker(name: String) {
        val l = lasso ?: return
        val c = clipOf(l)
        runCatching { Stickers.save(context, c, name.ifBlank { "Sticker" }, renderClip(c)) }
            .onSuccess { stickerVersion++; message = "Sticker « $name » enregistré : bouton ★ pour le réutiliser dans n'importe quel cahier." }
            .onFailure { message = "Impossible d'enregistrer le sticker." }
    }

    fun placeSticker(id: String) {
        val c = Stickers.load(context, id) ?: run { message = "Sticker illisible."; return }
        stickersOpen = false
        if (layout == Layout.PDF) setLayoutMode(Layout.SPLIT)
        val page = notesView.centerPage().coerceIn(0, nb.pages.lastIndex)
        val b = lassoBounds(Lasso(page, c.strokes.toMutableList(), c.shapes.toMutableList(), c.images.map { it.first }.toMutableList(), c.nodes.toMutableList(), c.plots.toMutableList()))
        val dx = (PAGE_W - b.width()) / 2 - b.left
        val dy = notesView.visibleTopInPage(page) + 80f - b.top
        pasteClip(c, page, dx, dy)
    }

    fun hasSelection() = selectedPlot != null || lasso != null || selected != null || selectedShape != null || draftPoly != null || selNode != null || selEdge != null
    fun clearSelection() {
        if (draftPoly != null) finishPolygon()
        select(null); selectShape(null); selNode = null; selEdge = null; lasso = null; selectedPlot = null
        notesView.invalidatePages()
    }
    /** Mode « spécial » dont on peut sortir par Retour (on revient au crayon). */
    fun inSpecialTool() = tool == Tool.SHAPE || tool == Tool.GRAPH || tool == Tool.SNIP || tool == Tool.SELECT || tool == Tool.ERASER

    /** Retour Android : désélectionne, puis quitte l'outil, sinon renvoie false (sortir du cahier). */
    fun backStep(): Boolean {
        if (hasSelection()) { clearSelection(); return true }
        if (inSpecialTool()) { selectTool(Tool.PEN); message = null; return true }
        return false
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

    // ------------------------------------------------------------ stylet Boox (SDK Onyx)
    var onyx: app.carnetduo.onyx.OnyxPen? = null
        private set
    private var onyxHost: android.view.View? = null
    val onyxExcludes = HashMap<String, android.graphics.Rect>()

    fun attachOnyx(host: android.view.View) {
        if (!(app.carnetduo.Prefs.eInk && app.carnetduo.Prefs.isBoox) || onyx != null) return
        onyxHost = host
        onyx = runCatching {
            app.carnetduo.onyx.OnyxPen(host, onStroke = { routeRaw(it, false) }, onErase = { routeRaw(it, true) })
        }.onFailure { android.util.Log.e("CarnetDuo", "SDK Onyx indisponible", it) }.getOrNull()
        host.post { updateOnyx() }
    }

    private fun offsetOf(v: android.view.View, host: android.view.View): IntArray {
        val a = IntArray(2); val b = IntArray(2)
        v.getLocationInWindow(a); host.getLocationInWindow(b)
        return intArrayOf(a[0] - b[0], a[1] - b[1])
    }

    private fun shownViews() = listOf(pdfView, notesView).filter { it.isShown && it.width > 1 && it.height > 1 }

    fun updateOnyx() {
        val o = onyx ?: return
        val host = onyxHost ?: return
        runCatching {
            val zones = shownViews().map { v -> val off = offsetOf(v, host); android.graphics.Rect(off[0], off[1], off[0] + v.width, off[1] + v.height) }
            val pen = currentPen()
            val br = brushFor(pen)
            val active = (tool == Tool.PEN || tool == Tool.HIGHLIGHTER) && zones.isNotEmpty()
            val color = if (pen == Pen.HIGHLIGHTER) 0xFF999999.toInt() else (br.colorIntArgb or 0xFF000000.toInt())
            o.update(zones, onyxExcludes.values.toList(), active, br.size * notesView.currentScale(), color, pen == Pen.HIGHLIGHTER)
        }.onFailure { android.util.Log.e("CarnetDuo", "Onyx", it) }
    }

    private fun routeRaw(pts: List<app.carnetduo.onyx.RawPt>, erase: Boolean) {
        val host = onyxHost ?: return
        if (pts.isEmpty()) return
        val v = shownViews().firstOrNull { v ->
            val off = offsetOf(v, host)
            pts[0].x >= off[0] && pts[0].x < off[0] + v.width && pts[0].y >= off[1] && pts[0].y < off[1] + v.height
        } ?: return
        val off = offsetOf(v, host)
        if (erase) v.rawErase(pts, off[0].toFloat(), off[1].toFloat()) else v.rawStroke(pts, off[0].toFloat(), off[1].toFloat())
        onyx?.refresh { refreshAll() }
    }

    fun close() {
        onyx?.close(); onyx = null
        saveNow()
        io.shutdown()
        pdf?.close()
    }
}
