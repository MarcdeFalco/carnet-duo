package app.carnetduo.view

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.strokes.Stroke
import androidx.input.motionprediction.MotionEventPredictor
import app.carnetduo.Prefs
import app.carnetduo.data.InkItem
import app.carnetduo.data.NOTE_ASPECT
import app.carnetduo.data.NoteImage
import app.carnetduo.data.PAGE_W
import app.carnetduo.data.Pen
import app.carnetduo.data.GEdge
import app.carnetduo.data.GNode
import app.carnetduo.data.Shape
import app.carnetduo.data.ShapeKind
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Un volet (PDF ou notes) : pages empilées verticalement, défilement et zoom aux doigts,
 * écriture au stylet avec Jetpack Ink (rendu basse latence).
 */
@SuppressLint("ViewConstructor")
class DocumentView(context: Context, private val ws: Workspace, val isPdf: Boolean) :
    FrameLayout(context), InProgressStrokesFinishedListener {

    private val margin = 30f
    private val gap = 30f
    private var tops = FloatArray(0)
    private var zoom = 1f
    private var sx = 0f
    private var sy = 0f

    private val pages = PagesView(context)
    private val inProgress = InProgressStrokesView(context)
    private val predictor = MotionEventPredictor.newInstance(this)
    private val scroller = OverScroller(context)

    init {
        setWillNotDraw(false)
        setBackgroundColor(if (isPdf) 0xFFD9D6CE.toInt() else 0xFFE6E3DC.toInt())
        addView(pages, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(inProgress, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inProgress.addFinishedStrokesListener(this)
    }

    // ================================================================ géométrie
    private fun count() = if (isPdf) ws.pdf?.pageCount ?: 0 else ws.nb.pages.size
    private fun aspect(i: Int) = if (isPdf) ws.pdf!!.aspects[i] else NOTE_ASPECT
    /** PDF affiché page par page (page pleine) plutôt qu'en défilement continu. */
    private val pageMode get() = isPdf && ws.pdfPageMode && count() > 0
    private fun cur() = ws.pdfPage.coerceIn(0, max(0, count() - 1))
    private fun visiblePages(): IntRange = if (pageMode) cur()..cur() else tops.indices
    private fun top(i: Int) = if (pageMode) margin else tops[i]
    private fun scale(): Float =
        if (pageMode) minOf(width / (PAGE_W + 2 * margin), height / (PAGE_W * aspect(cur()) + 2 * margin)) * zoom
        else width * zoom / (PAGE_W + 2 * margin)
    private fun docHeight() = when {
        pageMode -> PAGE_W * aspect(cur()) + 2 * margin
        tops.isEmpty() -> 0f
        else -> tops.last() + PAGE_W * aspect(tops.lastIndex) + margin
    }

    /** Mode page par page : affiche la page [i] en entier. */
    fun goToPage(i: Int) {
        if (count() == 0) return
        ws.pdfPage = i.coerceIn(0, count() - 1)
        scroller.forceFinished(true)
        zoom = 1f; sx = 0f; sy = 0f
        clampScroll()
        invalidatePages()
    }

    fun relayoutPages() {
        val n = count()
        tops = FloatArray(n)
        var y = margin
        for (i in 0 until n) { tops[i] = y; y += PAGE_W * aspect(i) + gap }
        clampScroll()
        invalidatePages()
    }

    fun invalidatePages() = pages.invalidate()

    private fun clampScroll() {
        val s = scale()
        val cw = (PAGE_W + 2 * margin) * s
        sx = if (cw <= width) -(width - cw) / 2f else sx.coerceIn(0f, cw - width)
        val ch = docHeight() * s
        sy = if (pageMode && ch <= height) -(height - ch) / 2f else sy.coerceIn(0f, max(0f, ch - height))
    }

    fun pageRect(i: Int, out: RectF): RectF {
        val s = scale()
        out.left = margin * s - sx
        out.top = top(i) * s - sy
        out.right = out.left + PAGE_W * s
        out.bottom = out.top + PAGE_W * aspect(i) * s
        return out
    }

    /** Matrice unités de page → écran. */
    fun pageMatrix(i: Int): Matrix {
        val s = scale()
        return Matrix().apply { setScale(s, s); postTranslate(margin * s - sx, top(i) * s - sy) }
    }

    private val tmp = RectF()
    fun currentScale() = scale()

    // ---------------------------------------------------------------- stylet Boox (écriture brute)
    /** Trait reçu du SDK Onyx ; [ox], [oy] = position de cette vue dans la vue hôte. */
    fun rawStroke(pts: List<app.carnetduo.onyx.RawPt>, ox: Float, oy: Float) {
        if (pts.isEmpty()) return
        val page = pageAt(pts[0].x - ox, pts[0].y - oy)
        if (page < 0) return
        val pen = ws.currentPen()
        val batch = androidx.ink.strokes.MutableStrokeInputBatch()
        val poly = ArrayList<Float>()
        val t0 = pts[0].t
        var lx = Float.NaN; var ly = Float.NaN; var lt = 0L
        for (r in pts) {
            val p = toPage(page, r.x - ox, r.y - oy)
            if (p[0] == lx && p[1] == ly) continue
            val t = max(lt, r.t - t0)
            batch.add(type = androidx.ink.brush.InputToolType.STYLUS, x = p[0], y = p[1], elapsedTimeMillis = t, pressure = r.p)
            if (poly.isEmpty() || hypot(p[0] - poly[poly.size - 2], p[1] - poly[poly.size - 1]) > 2f) { poly.add(p[0]); poly.add(p[1]) }
            lx = p[0]; ly = p[1]; lt = t
        }
        if (batch.size == 0) return
        ws.addStroke(isPdf, page, InkItem(pen, Stroke(ws.brushFor(pen), batch), poly.toFloatArray()))
    }

    fun rawErase(pts: List<app.carnetduo.onyx.RawPt>, ox: Float, oy: Float) {
        if (pts.isEmpty()) return
        val page = pageAt(pts[0].x - ox, pts[0].y - oy)
        if (page < 0) return
        strokePage = page
        val beforePage = if (isPdf) null else ws.nb.pages[page].snap()
        val beforeAnn = if (isPdf) ws.nb.annots(page).toList() else null
        eraseChanged = false; eraserPos = null
        for (r in pts) {
            val p = toPage(page, r.x - ox, r.y - oy)
            val last = eraserPos
            if (last != null) {
                val d = hypot(p[0] - last[0], p[1] - last[1])
                val step = max(2f, (if (ws.eraseArea) ws.eraserR() else 12f) * 0.6f)
                val n = (d / step).toInt()
                for (k in 1..n) { val f = k / (n + 1f); eraseAt(page, last[0] + (p[0] - last[0]) * f, last[1] + (p[1] - last[1]) * f) }
            }
            eraseAt(page, p[0], p[1])
        }
        eraserPos = null
        if (eraseChanged) { beforePage?.let { ws.pageChanged(page, it) }; beforeAnn?.let { ws.annotsChanged(page, it) } }
    }

    fun pageAt(x: Float, y: Float): Int {
        for (i in visiblePages()) {
            pageRect(i, tmp)
            if (y >= tmp.top - gap * scale() / 2 && y <= tmp.bottom + gap * scale() / 2) return i
        }
        return -1
    }

    private fun toPage(i: Int, x: Float, y: Float): FloatArray {
        val s = scale()
        return floatArrayOf((x + sx) / s - margin, (y + sy) / s - top(i))
    }

    fun centerPage(): Int {
        if (pageMode) return cur()
        val p = pageAt(width / 2f, height / 2f)
        if (p >= 0) return p
        val docY = (height / 2f + sy) / scale()
        return tops.indexOfLast { it <= docY }.coerceAtLeast(0)
    }

    fun visibleTopInPage(i: Int): Float = max(0f, sy / scale() - top(i))

    fun scrollToPage(i: Int) {
        if (i !in tops.indices) return
        if (pageMode) {
            goToPage(i)
            flashPage = i; flashStart = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
            return
        }
        scroller.forceFinished(true)
        val target = (tops[i] - 10f) * scale()
        val maxY = max(0f, docHeight() * scale() - height)
        scroller.startScroll(sx.toInt(), sy.toInt(), 0, (target.coerceIn(0f, maxY) - sy).toInt(), if (Prefs.eInk) 0 else 450)
        flashPage = i; flashStart = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    private fun setZoom(z: Float, cx: Float, cy: Float) {
        val s0 = scale()
        val docX = (cx + sx) / s0; val docY = (cy + sy) / s0
        zoom = z.coerceIn(0.5f, 4f)
        val s1 = scale()
        sx = docX * s1 - cx; sy = docY * s1 - cy
        clampScroll()
        invalidatePages()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { ws.updateOnyx() }
        if (oldw > 0 && w > 0) { val k = w.toFloat() / oldw; sy *= k; sx *= k }
        relayoutPages()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            sx = scroller.currX.toFloat(); sy = scroller.currY.toFloat()
            clampScroll()
            invalidatePages()
            postInvalidateOnAnimation()
        }
    }

    // ================================================================ dessin
    private var flashPage = -1
    private var flashStart = 0L
    private val shadow = Paint().apply { color = 0x33000000 }
    private val white = Paint().apply { color = 0xFFFFFFFF.toInt() }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val flash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFE0703A.toInt() }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0xFFE0703A.toInt(); strokeWidth = 4f; pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE0703A.toInt() }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val multiply = Paint().apply { blendMode = android.graphics.BlendMode.MULTIPLY }
    private val rotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2457C5.toInt() }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF23304A.toInt() }
    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE0703A.toInt() }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 26f }
    private val numText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6F7685.toInt(); textSize = 24f; textAlign = Paint.Align.RIGHT }
    private val snipFill = Paint().apply { color = 0x22E0703A }
    private val viewRect = RectF()

    private inner class PagesView(c: Context) : View(c) {
        override fun onDraw(c: Canvas) {
            if (Prefs.eInk) c.drawColor(android.graphics.Color.WHITE)
            viewRect.set(0f, 0f, width.toFloat(), height.toFloat())
            val r = RectF()
            for (i in visiblePages()) {
                pageRect(i, r)
                if (r.bottom < 0 || r.top > height) continue
                c.drawRect(r.left + 2, r.top + 3, r.right + 2, r.bottom + 3, shadow)
                if (isPdf) drawPdfPage(c, i, r) else drawNotePage(c, i, r)
                c.drawText("${i + 1}", r.right, r.bottom + 26f, numText)
                if (i == flashPage) {
                    val t = (SystemClock.uptimeMillis() - flashStart) / 1200f
                    if (t < 1f) {
                        flash.alpha = ((1 - t) * 255).toInt(); flash.strokeWidth = 10f * (1 - t) + 2f
                        c.drawRect(r, flash); postInvalidateOnAnimation()
                    } else flashPage = -1
                }
            }
            // Rectangle de capture en cours
            if (mode == Mode.SNIP && strokePage >= 0) {
                val m = pageMatrix(strokePage)
                val sr = RectF(snipRect()); m.mapRect(sr)
                c.drawRect(sr, snipFill); c.drawRect(sr, selPaint)
            }
        }

        private fun drawPdfPage(c: Canvas, i: Int, r: RectF) {
            val pdf = ws.pdf ?: return
            val bmp = pdf.cached(i)
            if (bmp != null) c.drawBitmap(bmp, null, r, bmpPaint) else c.drawRect(r, white)
            pdf.request(i, r.width().toInt()) { invalidate() }
            drawStrokes(c, i, r, ws.nb.annots(i))
            if (holdShape != null && strokePage == i) drawShape(c, holdShape!!, pageMatrix(i), 0xFFE0703A.toInt())
            drawOverlay(c, i)
        }

        private fun drawNotePage(c: Canvas, i: Int, r: RectF) {
            val page = ws.nb.pages[i]
            drawPaper(c, page.paper, r, viewRect)
            val s = scale()
            val sel = ws.selected
            for (im in page.images) {
                val d = RectF(r.left + im.x * s, r.top + im.y * s, r.left + (im.x + im.w) * s, r.top + (im.y + im.h) * s)
                val b = ws.image(im.id)
                if (b != null) c.drawBitmap(b, null, d, bmpPaint) else c.drawRect(d, white)
                if (ws.hasPdf) {
                    val label = "PDF p. ${im.linkPage + 1}"
                    val tw = badgeText.measureText(label)
                    c.drawRoundRect(d.left - 8, d.top - 22, d.left + tw + 12, d.top + 10, 16f, 16f, badgeBg)
                    c.drawText(label, d.left + 2, d.top + 2, badgeText)
                }
                if (sel != null && sel.second === im) {
                    c.drawRect(d.left - 6, d.top - 6, d.right + 6, d.bottom + 6, selPaint)
                    c.drawCircle(d.right, d.bottom, 16f, handle)
                }
            }
            val m0 = pageMatrix(i)
            c.save(); c.clipRect(r)
            for (pl in page.plots) {
                val mm = if (plotDrag != null && ws.selectedPlot?.second === pl) m0 else m0
                drawPlot(c, pl, mm, Prefs.eInk, Prefs.handDrawn)
                if (ws.selectedPlot?.second === pl) {
                    val b = RectF(pl.x, pl.y, pl.x + pl.w, pl.y + pl.h); m0.mapRect(b)
                    c.drawRect(b.left - 6, b.top - 6, b.right + 6, b.bottom + 6, selPaint)
                    c.drawCircle(b.right, b.bottom, 16f, handle)
                }
            }
            c.restore()
            drawStrokes(c, i, r, page.strokes)
            val m = pageMatrix(i)
            c.save(); c.clipRect(r)
            for (shp in page.shapes) drawShape(c, shp, m)
            if (newShape != null && strokePage == i) drawShape(c, newShape!!, m)
            if (holdShape != null && strokePage == i) drawShape(c, holdShape!!, m, 0xFFE0703A.toInt())
            ws.draftPoly?.let { (pg, d) ->
                if (pg == i) {
                    drawShape(c, d, m)
                    for (h in d.pts) { val q = floatArrayOf(h[0], h[1]); m.mapPoints(q); c.drawCircle(q[0], q[1], 9f, handle) }
                }
            }
            ws.selectedShape?.let { (pg, sh) ->
                if (pg == i) {
                    val b = selBox(sh); val sb = RectF(b); m.mapRect(sb)
                    c.drawRect(sb, selPaint)
                    val rh = rotHandle(b).also { m.mapPoints(it) }
                    c.drawLine(sb.centerX(), sb.top, rh[0], rh[1], selPaint)
                    c.drawCircle(rh[0], rh[1], 17f, handleRing); c.drawCircle(rh[0], rh[1], 13f, rotPaint)
                    for (q in boxCorners(b)) { m.mapPoints(q); c.drawRect(q[0] - 11f, q[1] - 11f, q[0] + 11f, q[1] + 11f, handleRing); c.drawRect(q[0] - 8f, q[1] - 8f, q[0] + 8f, q[1] + 8f, boxPaint) }
                    for (h in handles(sh)) {
                        val q = floatArrayOf(h[0], h[1]); m.mapPoints(q)
                        c.drawCircle(q[0], q[1], 15f, handleRing); c.drawCircle(q[0], q[1], 11f, handle)
                    }
                }
            }
            drawGraph(
                c, page, m, { st, mm -> ws.drawInk(c, st, mm) },
                ws.selNode?.takeIf { it.first == i }?.second,
                ws.selEdge?.takeIf { it.first == i }?.second,
                if (strokePage == i && gAct == GAct.EDGE) gDraft?.let { d -> gNode?.let { it to d } } else null,
            )
            drawOverlay(c, i)
            c.restore()
        }

        private fun drawStrokes(c: Canvas, i: Int, r: RectF, list: List<InkItem>) {
            if (list.isEmpty()) return
            val m = pageMatrix(i)
            c.save()
            c.clipRect(r)
            // Surligneur en mode « produit » : le texte dessous reste net et noir
            if (list.any { it.pen == Pen.HIGHLIGHTER }) {
                c.saveLayer(r, multiply)
                for (it in list) if (it.pen == Pen.HIGHLIGHTER) ws.drawInk(c, it.stroke, matFor(i, it, m))
                c.restore()
            }
            for (it in list) if (it.pen == Pen.PEN) ws.drawInk(c, it.stroke, matFor(i, it, m))
            c.restore()
        }
    }

    // ================================================================ entrées
    private enum class Mode { INK, ERASE, SNIP, MOVE, RESIZE, SHAPE_NEW, SHAPE_MOVE, SHAPE_HANDLE, SHAPE_SCALE, SHAPE_ROTATE, GRAPH, LASSO, LASSO_MOVE, PLOT }
    private var pivot = floatArrayOf(0f, 0f)
    private var startMeasure = 0f

    /** Cadre de sélection d'une forme, un peu agrandi. */
    private fun selBox(sh: Shape): RectF { val b = bounds(sh); val pad = 18f / scale(); b.inset(-pad, -pad); return b }
    private fun rotHandle(b: RectF) = floatArrayOf(b.centerX(), b.top - 48f / scale())
    private fun boxCorners(b: RectF) = listOf(
        floatArrayOf(b.left, b.top), floatArrayOf(b.right, b.top), floatArrayOf(b.right, b.bottom), floatArrayOf(b.left, b.bottom),
    )
    private var newShape: Shape? = null
    private var holdShape: Shape? = null
    private var editShape: Shape? = null
    private var editBefore: List<FloatArray> = emptyList()
    private var editHandle = -1
    private val erasedShapes = ArrayList<Pair<Shape, Int>>()
    private var holdAnchor = floatArrayOf(0f, 0f)
    private val holdCheck = Runnable {
        if (mode == Mode.INK && holdShape == null && ws.recognizeShapes) {
            holdShape = if (strokePen == Pen.HIGHLIGHTER)
                recognize(poly.toFloatArray(), ws.shapeColor(), ws.shapeWidth())?.takeIf { it.kind == ShapeKind.LINE }?.also { snapLine(it) }
            else if (!isPdf) recognize(poly.toFloatArray(), ws.shapeColor(), ws.shapeWidth()) else null
            if (holdShape != null) { performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); invalidatePages() }
        }
    }

    /** Tolérance de sélection en unités de page (~ 28 px à l'écran). */
    private fun tol() = 28f / scale()

    /** Gère un appui stylet sur une forme existante (poignée, déplacement). Renvoie true si traité. */
    private fun grabShape(page: Int, p: FloatArray): Boolean {
        if (isPdf) return false
        val sel = ws.selectedShape
        if (sel != null && sel.first == page) {
            val hs = handles(sel.second)
            val hi = hs.indices.minByOrNull { hypot(hs[it][0] - p[0], hs[it][1] - p[1]) }
            if (hi != null && hypot(hs[hi][0] - p[0], hs[hi][1] - p[1]) < tol()) {
                mode = Mode.SHAPE_HANDLE; editShape = sel.second; editHandle = hi
                editBefore = sel.second.copyPts(); moveStart = p
                return true
            }
            val b = selBox(sel.second)
            val rh = rotHandle(b)
            if (hypot(rh[0] - p[0], rh[1] - p[1]) < tol()) {
                mode = Mode.SHAPE_ROTATE; editShape = sel.second; editBefore = sel.second.copyPts()
                pivot = floatArrayOf(b.centerX(), b.centerY())
                startMeasure = kotlin.math.atan2(p[1] - pivot[1], p[0] - pivot[0])
                return true
            }
            val cs = boxCorners(b)
            val ci = cs.indices.firstOrNull { hypot(cs[it][0] - p[0], cs[it][1] - p[1]) < tol() }
            if (ci != null) {
                mode = Mode.SHAPE_SCALE; editShape = sel.second; editBefore = sel.second.copyPts()
                pivot = cs[(ci + 2) % 4]
                startMeasure = max(1f, hypot(p[0] - pivot[0], p[1] - pivot[1]))
                return true
            }
        }
        val hit = ws.nb.pages[page].shapes.lastOrNull { hitShape(it, p[0], p[1], tol() * 0.6f) } ?: return false
        ws.selectShape(page to hit)
        mode = Mode.SHAPE_MOVE; editShape = hit; editBefore = hit.copyPts(); moveStart = p
        return true
    }
    private var mode: Mode? = null
    private var stylusId = -1
    private var strokeId: InProgressStrokeId? = null
    private var strokePage = -1
    private var strokePen = Pen.PEN
    private val poly = ArrayList<Float>()
    private val pendingStrokes = HashMap<InProgressStrokeId, Triple<Int, Pen, FloatArray>>()
    private val erased = ArrayList<Pair<InkItem, Int>>()
    private var snip0 = floatArrayOf(0f, 0f)
    private var snip1 = floatArrayOf(0f, 0f)
    private var moveImg: NoteImage? = null
    private var moveFrom = RectF()
    private var moveStart = floatArrayOf(0f, 0f)

    private fun snipRect() = RectF(
        minOf(snip0[0], snip1[0]), minOf(snip0[1], snip1[1]),
        maxOf(snip0[0], snip1[0]), maxOf(snip0[1], snip1[1]),
    )

    private fun isStylus(ev: MotionEvent, idx: Int): Boolean {
        val t = ev.getToolType(idx)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER || t == MotionEvent.TOOL_TYPE_MOUSE
    }

    override fun onInterceptTouchEvent(ev: MotionEvent) = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        predictor.record(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = ev.actionIndex
                if (stylusId == -1 && isStylus(ev, idx)) {
                    cancelFingers()
                    stylusDown(ev, idx)
                } else if (stylusId == -1) fingerEvent(ev)
            }
            MotionEvent.ACTION_MOVE -> if (stylusId != -1) stylusMove(ev) else fingerEvent(ev)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (stylusId != -1 && ev.getPointerId(ev.actionIndex) == stylusId) stylusUp(ev, cancel = false)
                else if (stylusId == -1) fingerEvent(ev)
            }
            MotionEvent.ACTION_CANCEL -> {
                if (stylusId != -1) stylusUp(ev, cancel = true)
                cancelFingers()
            }
        }
        return true
    }

    // ---------------------------------------------------------------- stylet
    private fun stylusDown(ev: MotionEvent, idx: Int) {
        val x = ev.getX(idx); val y = ev.getY(idx)
        val page = pageAt(x, y)
        if (page < 0) return
        stylusId = ev.getPointerId(idx)
        strokePage = page
        scroller.forceFinished(true)
        val eraserTip = ev.getToolType(idx) == MotionEvent.TOOL_TYPE_ERASER ||
            (ev.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
        val tool = if (eraserTip) Tool.ERASER else ws.tool
        val p = toPage(page, x, y)
        when (tool) {
            Tool.PEN, Tool.HIGHLIGHTER -> {
                requestUnbufferedDispatch(ev)
                mode = Mode.INK
                strokePen = if (tool == Tool.HIGHLIGHTER) Pen.HIGHLIGHTER else Pen.PEN
                val toWorld = Matrix().also { pageMatrix(page).invert(it) }
                if (Prefs.eInk) {
                    strokeId = null
                    simpleBrush = ws.brushFor(strokePen)
                    simpleBatch = androidx.ink.strokes.MutableStrokeInputBatch()
                    simpleT0 = ev.eventTime; simpleLast = null
                    simplePath.reset(); simplePath.moveTo(p[0], p[1])
                    addSimple(p, ev.getPressure(ev.findPointerIndex(stylusId).coerceAtLeast(0)), ev.eventTime)
                } else strokeId = inProgress.startStroke(ev, stylusId, ws.brushFor(strokePen), toWorld, Matrix())
                poly.clear(); poly.add(p[0]); poly.add(p[1])
                holdAnchor = p; holdShape = null
                if (canRecognize()) postDelayed(holdCheck, 700)
            }
            Tool.ERASER -> {
                mode = Mode.ERASE; eraseChanged = false
                if (isPdf) { eraseBeforeAnn = ws.nb.annots(page).toList(); eraseBeforePage = null }
                else { eraseBeforePage = ws.nb.pages[page].snap(); eraseBeforeAnn = null }
                eraseAt(page, p[0], p[1])
            }
            Tool.GRAPH -> {
                if (isPdf) { ws.message = "Les diagrammes se dessinent dans les notes."; stylusId = -1; return }
                graphDown(page, p)
            }
            Tool.SHAPE -> {
                if (isPdf) { ws.message = "Les formes se dessinent dans les notes."; stylusId = -1; return }
                if (ws.draftPoly == null && grabShape(page, p)) return
                ws.selectShape(null)
                if (ws.shapeKind == ShapeKind.POLYGON) {
                    val d = ws.draftPoly
                    if (d == null || d.first != page) {
                        ws.finishPolygon()
                        ws.draftPoly = page to Shape(ShapeKind.POLYGON, mutableListOf(p.copyOf()), ws.shapeColor(), ws.shapeWidth(), ws.dashed)
                    } else {
                        val first = d.second.pts[0]
                        if (d.second.pts.size >= 3 && hypot(first[0] - p[0], first[1] - p[1]) < tol()) ws.finishPolygon()
                        else d.second.pts.add(p.copyOf())
                    }
                    invalidatePages(); stylusId = -1; return
                }
                mode = Mode.SHAPE_NEW
                newShape = Shape(ws.shapeKind, mutableListOf(p.copyOf(), p.copyOf()), ws.shapeColor(), ws.shapeWidth(), ws.dashed)
            }
            Tool.SNIP -> {
                if (!isPdf) { ws.message = "La capture se fait sur le PDF."; stylusId = -1; return }
                mode = Mode.SNIP; snip0 = p; snip1 = p.copyOf()
            }
            Tool.SELECT -> {
                if (isPdf) { ws.message = "La sélection fonctionne dans les notes. Pour copier un morceau du PDF, utilise la capture ⬚."; stylusId = -1; return }
                ws.lasso?.let { l ->
                    if (l.page == page && lassoBox(l).contains(p[0], p[1])) {
                        mode = Mode.LASSO_MOVE; lassoStart = p; lassoD = floatArrayOf(0f, 0f); return
                    }
                    ws.lasso = null
                }
                if (grabShape(page, p)) return
                val pls = ws.nb.pages[page].plots
                val pl = pls.lastOrNull { hypot(p[0] - (it.x + it.w), p[1] - (it.y + it.h)) < 30f } ?: pls.lastOrNull { it.contains(p[0], p[1]) }
                if (pl != null) {
                    ws.select(null); ws.selectShape(null)
                    ws.selectedPlot = page to pl
                    mode = Mode.PLOT
                    plotDrag = PlotDrag(pl, p, RectF(pl.x, pl.y, pl.x + pl.w, pl.y + pl.h),
                        hypot(p[0] - (pl.x + pl.w), p[1] - (pl.y + pl.h)) < 40f, ws.nb.pages[page].snap())
                    invalidatePages(); return
                }
                ws.selectedPlot = null
                val img = ws.nb.pages[page].images.lastOrNull { it.contains(p[0], p[1]) }
                    ?: ws.nb.pages[page].images.lastOrNull { hypot(p[0] - (it.x + it.w), p[1] - (it.y + it.h)) < 30f }
                if (img == null) {
                    ws.select(null); ws.selectShape(null)
                    mode = Mode.LASSO; lassoPts.clear(); lassoPts.add(p[0]); lassoPts.add(p[1])
                    invalidatePages(); return
                }
                ws.select(page to img)
                val corner = hypot(p[0] - (img.x + img.w), p[1] - (img.y + img.h)) < 40f
                mode = if (corner) Mode.RESIZE else Mode.MOVE
                moveImg = img; moveFrom = RectF(img.x, img.y, img.x + img.w, img.y + img.h); moveStart = p
            }
        }
    }

    private fun stylusMove(ev: MotionEvent) {
        val idx = ev.findPointerIndex(stylusId)
        if (idx < 0) return
        when (mode) {
            Mode.INK -> {
                val simple = simpleBatch != null
                if (!simple) {
                    val id = strokeId ?: return
                    val predicted = predictor.predict()
                    try { inProgress.addToStroke(ev, stylusId, id, predicted) } finally { predicted?.recycle() }
                }
                for (h in 0..ev.historySize) {
                    val x = if (h < ev.historySize) ev.getHistoricalX(idx, h) else ev.getX(idx)
                    val y = if (h < ev.historySize) ev.getHistoricalY(idx, h) else ev.getY(idx)
                    val p = toPage(strokePage, x, y)
                    if (simple) {
                        val pr = if (h < ev.historySize) ev.getHistoricalPressure(idx, h) else ev.getPressure(idx)
                        val t = if (h < ev.historySize) ev.getHistoricalEventTime(h) else ev.eventTime
                        addSimple(p, pr, t); simplePath.lineTo(p[0], p[1])
                    }
                    val n = poly.size
                    if (hypot(p[0] - poly[n - 2], p[1] - poly[n - 1]) > 2f) { poly.add(p[0]); poly.add(p[1]) }
                    if (hypot(p[0] - holdAnchor[0], p[1] - holdAnchor[1]) > 14f / scale() + 4f) {
                        holdAnchor = p
                        removeCallbacks(holdCheck)
                        if (holdShape != null) { holdShape = null; invalidatePages() }
                        if (canRecognize()) postDelayed(holdCheck, 700)
                    }
                }
                if (simple) invalidatePages()
            }
            Mode.ERASE -> {
                for (h in 0..ev.historySize) {
                    val x = if (h < ev.historySize) ev.getHistoricalX(idx, h) else ev.getX(idx)
                    val y = if (h < ev.historySize) ev.getHistoricalY(idx, h) else ev.getY(idx)
                    val p = toPage(strokePage, x, y)
                    // Interpole entre deux événements pour ne rien laisser passer
                    val last = eraserPos
                    if (last != null) {
                        val d = hypot(p[0] - last[0], p[1] - last[1])
                        val step = max(2f, (if (ws.eraseArea) ws.eraserR() else 12f) * 0.6f)
                        val n = (d / step).toInt()
                        for (k in 1..n) { val f = k / (n + 1f); eraseAt(strokePage, last[0] + (p[0] - last[0]) * f, last[1] + (p[1] - last[1]) * f) }
                    }
                    eraseAt(strokePage, p[0], p[1])
                }
            }
            Mode.SNIP -> { snip1 = toPage(strokePage, ev.getX(idx), ev.getY(idx)); invalidatePages() }
            Mode.SHAPE_NEW -> {
                val p = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                val sh = newShape ?: return
                sh.pts[1][0] = p[0]; sh.pts[1][1] = p[1]
                invalidatePages()
            }
            Mode.SHAPE_MOVE -> {
                val sh = editShape ?: return
                val p = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                sh.setPts(editBefore)
                translate(sh, p[0] - moveStart[0], p[1] - moveStart[1])
                invalidatePages()
            }
            Mode.SHAPE_SCALE -> {
                val sh = editShape ?: return
                val p = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                val k = max(0.05f, hypot(p[0] - pivot[0], p[1] - pivot[1]) / startMeasure)
                scaleFrom(sh, editBefore, pivot[0], pivot[1], k)
                invalidatePages()
            }
            Mode.SHAPE_ROTATE -> {
                val sh = editShape ?: return
                val p = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                var a = kotlin.math.atan2(p[1] - pivot[1], p[0] - pivot[0]) - startMeasure
                val step = (Math.PI / 12).toFloat()   // aimantation tous les 15°
                val snapped = kotlin.math.round(a / step) * step
                if (abs(a - snapped) < 0.07f) a = snapped
                rotateFrom(sh, editBefore, pivot[0], pivot[1], a)
                invalidatePages()
            }
            Mode.GRAPH -> graphMove(toPage(strokePage, ev.getX(idx), ev.getY(idx)))
            Mode.SHAPE_HANDLE -> {
                val sh = editShape ?: return
                val p = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                moveHandle(sh, editHandle, p[0], p[1])
                if (sh.kind == ShapeKind.RECT || sh.kind == ShapeKind.ELLIPSE) { sh.normalize(); editHandle = handleIndexAfter(sh, p[0], p[1]) }
                invalidatePages()
            }
            Mode.LASSO -> {
                for (h in 0..ev.historySize) {
                    val x = if (h < ev.historySize) ev.getHistoricalX(idx, h) else ev.getX(idx)
                    val y = if (h < ev.historySize) ev.getHistoricalY(idx, h) else ev.getY(idx)
                    val p = toPage(strokePage, x, y); lassoPts.add(p[0]); lassoPts.add(p[1])
                }
                invalidatePages()
            }
            Mode.PLOT -> plotDrag?.let { d ->
                val p = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                val dx = p[0] - d.start[0]; val dy = p[1] - d.start[1]
                if (d.resize) { d.plot.w = (d.from.width() + dx).coerceIn(160f, PAGE_W); d.plot.h = (d.from.height() + dy).coerceIn(120f, PAGE_W * NOTE_ASPECT) }
                else { d.plot.x = d.from.left + dx; d.plot.y = d.from.top + dy }
                d.moved = true
                invalidatePages()
            }
            Mode.LASSO_MOVE -> {
                val p = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                lassoD = floatArrayOf(p[0] - lassoStart[0], p[1] - lassoStart[1])
                invalidatePages()
            }
            Mode.MOVE, Mode.RESIZE -> {
                val img = moveImg ?: return
                val p = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                val dx = p[0] - moveStart[0]; val dy = p[1] - moveStart[1]
                if (mode == Mode.MOVE) {
                    img.x = (moveFrom.left + dx).coerceIn(-img.w / 2, PAGE_W - img.w / 2)
                    img.y = (moveFrom.top + dy).coerceIn(0f, PAGE_W * NOTE_ASPECT - img.h / 2)
                } else {
                    val ratio = moveFrom.height() / moveFrom.width()
                    img.w = (moveFrom.width() + dx).coerceIn(80f, PAGE_W); img.h = img.w * ratio
                }
                invalidatePages()
            }
            null -> {}
        }
    }

    private fun stylusUp(ev: MotionEvent, cancel: Boolean) {
        when (mode) {
            Mode.INK -> if (simpleBatch != null) {
                removeCallbacks(holdCheck)
                val hs = holdShape
                holdShape = null
                val batch = simpleBatch!!
                simpleBatch = null
                if (!cancel) when {
                    hs != null && strokePen == Pen.HIGHLIGHTER -> straightHighlight(strokePage, hs)
                    hs != null -> ws.addShape(strokePage, hs)
                    batch.size >= 1 -> {
                        val st = Stroke(simpleBrush ?: ws.brushFor(strokePen), batch)
                        if (strokePage < count()) ws.addStroke(isPdf, strokePage, InkItem(strokePen, st, poly.toFloatArray()))
                    }
                }
                simplePath.reset()
            } else strokeId?.let { id ->
                removeCallbacks(holdCheck)
                val hs = holdShape
                holdShape = null
                if (cancel) inProgress.cancelStroke(id, ev)
                else if (hs != null && strokePen == Pen.HIGHLIGHTER) {
                    inProgress.cancelStroke(id, ev)
                    straightHighlight(strokePage, hs)
                } else if (hs != null) {
                    inProgress.cancelStroke(id, ev)
                    ws.addShape(strokePage, hs)
                } else {
                    pendingStrokes[id] = Triple(strokePage, strokePen, poly.toFloatArray())
                    inProgress.finishStroke(ev, stylusId, id)
                }
            }
            Mode.ERASE -> {
                eraserPos = null
                if (eraseChanged) {
                    eraseBeforePage?.let { ws.pageChanged(strokePage, it) }
                    eraseBeforeAnn?.let { ws.annotsChanged(strokePage, it) }
                }
            }
            Mode.SHAPE_NEW -> {
                val sh = newShape
                newShape = null
                if (sh != null && !cancel) {
                    val (a, b) = sh.pts
                    if (hypot(a[0] - b[0], a[1] - b[1]) > 8f) { sh.normalize(); ws.addShape(strokePage, sh); ws.selectShape(strokePage to sh) }
                }
            }
            Mode.SHAPE_MOVE, Mode.SHAPE_HANDLE, Mode.SHAPE_SCALE, Mode.SHAPE_ROTATE -> editShape?.let { ws.shapeEdited(it, editBefore) }
            Mode.GRAPH -> graphUp(if (cancel) null else ev.findPointerIndex(stylusId).takeIf { it >= 0 }?.let { toPage(strokePage, ev.getX(it), ev.getY(it)) })
            Mode.SNIP -> if (!cancel) {
                val idx = ev.findPointerIndex(stylusId)
                if (idx >= 0) snip1 = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                android.util.Log.i("CarnetDuo", "capture page=$strokePage rect=${snipRect()}")
                ws.makeSnip(strokePage, snipRect())
            }
            Mode.MOVE, Mode.RESIZE -> moveImg?.let { ws.moveImage(it, moveFrom) }
            Mode.LASSO -> {
                if (!cancel && lassoPts.size >= 6) {
                    val l = lassoPick(strokePage, ws.nb.pages[strokePage], lassoPts.toFloatArray())
                    ws.lasso = if (l.isEmpty()) null else l
                    if (l.isEmpty()) ws.message = "Rien dans la zone entourée."
                }
                lassoPts.clear()
            }
            Mode.PLOT -> { plotDrag?.let { if (it.moved) ws.pageChanged(strokePage, it.before) }; plotDrag = null }
            Mode.LASSO_MOVE -> {
                val d = lassoD
                lassoD = floatArrayOf(0f, 0f)
                if (!cancel && (d[0] != 0f || d[1] != 0f)) ws.moveLasso(d[0], d[1])
            }
            null -> {}
        }
        mode = null; stylusId = -1; strokeId = null; moveImg = null; editShape = null
        invalidatePages()
    }

    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
        for ((id, stroke) in strokes) {
            val (page, pen, pl) = pendingStrokes.remove(id) ?: continue
            if (page < count()) ws.addStroke(isPdf, page, InkItem(pen, stroke, pl))
        }
        invalidatePages()
        inProgress.removeFinishedStrokes(strokes.keys)
    }

    private var eraseBeforePage: PageSnap? = null
    private var eraseBeforeAnn: List<InkItem>? = null
    private var eraseChanged = false
    private var eraserPos: FloatArray? = null

    private fun eraseAt(page: Int, x: Float, y: Float) {
        val area = ws.eraseArea
        val r = if (area) ws.eraserR() else 12f
        eraserPos = floatArrayOf(x, y)
        val list = ws.strokesOf(isPdf, page)
        var changed = false
        if (!isPdf) {
            val shapes = ws.nb.pages[page].shapes
            for (i in shapes.indices.reversed()) {
                val sh = shapes[i]
                if (distToOutline(sh, x, y) < r + sh.width / 2) {
                    shapes.removeAt(i); changed = true
                    if (area) list.addAll(shapeToInk(sh))
                    if (ws.selectedShape?.second === sh) ws.selectShape(null)
                }
            }
        }
        for (i in list.indices.reversed()) {
            if (area) {
                val parts = cutInk(list[i], x, y, r) ?: continue
                list.removeAt(i); list.addAll(i, parts); changed = true
            } else if (list[i].hit(x, y, r)) { list.removeAt(i); changed = true }
        }
        if (!isPdf) {
            val pg = ws.nb.pages[page]
            for (n in pg.nodes) {
                val rm = n.label.filter { it.ink.hit(x - (n.x - it.ox), y - (n.y - it.oy), r) }
                if (rm.isNotEmpty()) { n.label.removeAll(rm); changed = true }
            }
            val hitEdges = pg.edges.filter { e ->
                val a = pg.node(e.from); val b = pg.node(e.to)
                a != null && b != null && distToEdge(edgeGeom(e, a, b), x, y) < max(10f, r)
            }
            if (hitEdges.isNotEmpty()) { pg.edges.removeAll(hitEdges); changed = true }
            val hitNodes = pg.nodes.filter { abs(hypot(it.x - x, it.y - y) - it.r) < max(8f, r) }
            if (hitNodes.isNotEmpty()) {
                val ids = hitNodes.map { it.id }.toSet()
                pg.nodes.removeAll(hitNodes); pg.edges.removeAll { it.from in ids || it.to in ids }
                changed = true
            }
        }
        if (changed) eraseChanged = true
        invalidatePages()
    }

    // ---------------------------------------------------------------- doigts
    private val fingers = HashMap<Int, FloatArray>()
    private var gStart = 0L
    private var gMax = 0
    private var gMoved = 0f
    private var pinchD0 = 0f
    private var pinchZ0 = 1f
    private var zoomed = false
    private var vt: VelocityTracker? = null
    private var lastTap = floatArrayOf(0f, 0f)

    private fun cancelFingers() {
        fingers.clear(); vt?.recycle(); vt = null; gMax = 0
    }

    private fun centroid(): FloatArray {
        var x = 0f; var y = 0f
        for (p in fingers.values) { x += p[0]; y += p[1] }
        return floatArrayOf(x / fingers.size, y / fingers.size)
    }

    private fun spread(): Float {
        val c = centroid(); var d = 0f
        for (p in fingers.values) d += hypot(p[0] - c[0], p[1] - c[1])
        return d / fingers.size
    }

    private fun fingerEvent(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = ev.actionIndex
                if (fingers.isEmpty()) {
                    scroller.forceFinished(true)
                    gStart = SystemClock.uptimeMillis(); gMax = 0; gMoved = 0f; zoomed = false
                    vt?.recycle(); vt = VelocityTracker.obtain()
                    lastTap = floatArrayOf(ev.getX(i), ev.getY(i))
                }
                vt?.addMovement(ev)
                fingers[ev.getPointerId(i)] = floatArrayOf(ev.getX(i), ev.getY(i))
                gMax = max(gMax, fingers.size)
                if (fingers.size >= 2) { pinchD0 = spread(); pinchZ0 = zoom }
            }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(ev)
                val c0 = centroid()
                for (k in 0 until ev.pointerCount) {
                    val p = fingers[ev.getPointerId(k)] ?: continue
                    gMoved += abs(ev.getX(k) - p[0]) + abs(ev.getY(k) - p[1])
                    p[0] = ev.getX(k); p[1] = ev.getY(k)
                }
                if (fingers.isEmpty()) return
                val c1 = centroid()
                sx -= c1[0] - c0[0]; sy -= c1[1] - c0[1]
                if (fingers.size >= 2 && pinchD0 > 0f) {
                    val ratio = spread() / pinchD0
                    if (zoomed || abs(ratio - 1f) > 0.06f) { zoomed = true; setZoom(pinchZ0 * ratio, c1[0], c1[1]) }
                }
                clampScroll()
                invalidatePages()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                vt?.addMovement(ev)
                fingers.remove(ev.getPointerId(ev.actionIndex))
                if (fingers.size >= 2) { pinchD0 = spread(); pinchZ0 = zoom }
                if (fingers.isNotEmpty()) return
                val dur = SystemClock.uptimeMillis() - gStart
                val upX = ev.getX(ev.actionIndex) - lastTap[0]
                val upY = ev.getY(ev.actionIndex) - lastTap[1]
                if (pageMode && gMax == 1 && !zoomed && zoom <= 1.05f && abs(upX) > 120f && abs(upX) > 1.5f * abs(upY)) {
                    goToPage(cur() + if (upX < 0) 1 else -1)
                    vt?.recycle(); vt = null
                    return
                }
                if (!zoomed && dur < 300 && gMoved < 24f * gMax) {
                    when (gMax) {
                        2 -> ws.undo()
                        3 -> ws.redo()
                        1 -> onTap(lastTap[0], lastTap[1])
                    }
                } else if (!zoomed && gMax == 1 && !Prefs.eInk) {
                    vt?.computeCurrentVelocity(1000)
                    val vx = -(vt?.xVelocity ?: 0f); val vy = -(vt?.yVelocity ?: 0f)
                    val s = scale()
                    val maxX = max(0f, (PAGE_W + 2 * margin) * s - width).toInt()
                    val maxY = max(0f, docHeight() * s - height).toInt()
                    scroller.fling(sx.toInt(), sy.toInt(), vx.toInt(), vy.toInt(), minOf(0, sx.toInt()), max(maxX, sx.toInt()), 0, maxY)
                    postInvalidateOnAnimation()
                }
                vt?.recycle(); vt = null
            }
        }
    }

    private fun onTap(x: Float, y: Float) {
        if (isPdf) return
        val page = pageAt(x, y)
        if (page < 0) return
        val p = toPage(page, x, y)
        val img = ws.nb.pages[page].images.lastOrNull { it.contains(p[0], p[1]) } ?: return
        ws.followLink(img)
    }

    // ================================================================ diagrammes
    private enum class GAct { NONE, NEW_NODE, MOVE_NODE, EDGE, BEND }
    private var gAct = GAct.NONE
    private var gBefore: Pair<List<GNode>, List<GEdge>>? = null
    private var gNode: GNode? = null
    private var gEdge: GEdge? = null
    private var gP0 = floatArrayOf(0f, 0f)
    private var gNodeStart = floatArrayOf(0f, 0f)
    private var gDraft: FloatArray? = null
    private var gFar = 0f
    private var gFarAngle = 0f

    private fun nodeAt(pg: app.carnetduo.data.NotePage, x: Float, y: Float) =
        pg.nodes.lastOrNull { hypot(it.x - x, it.y - y) <= it.r + 8f }

    private fun graphDown(page: Int, p: FloatArray) {
        mode = Mode.GRAPH
        val pg = ws.nb.pages[page]
        gBefore = pg.graphSnapshot(); gP0 = p; gDraft = null; gFar = 0f; gNode = null; gEdge = null
        // Poignée de courbure de l'arête sélectionnée
        val se = ws.selectedEdge()
        if (se != null && ws.selEdge?.first == page) {
            val a = pg.node(se.from); val b = pg.node(se.to)
            if (a != null && b != null) {
                val h = edgeGeom(se, a, b).handle
                if (hypot(h[0] - p[0], h[1] - p[1]) < tol()) { gAct = GAct.BEND; gEdge = se; return }
            }
        }
        val n = nodeAt(pg, p[0], p[1])
        if (n != null) {
            gNode = n; gNodeStart = floatArrayOf(n.x, n.y)
            gAct = if (ws.selNode?.second == n.id) GAct.MOVE_NODE else GAct.EDGE
            return
        }
        val e = pg.edges.lastOrNull { ed ->
            val a = pg.node(ed.from); val b = pg.node(ed.to)
            a != null && b != null && distToEdge(edgeGeom(ed, a, b), p[0], p[1]) < tol() * 0.6f
        }
        if (e != null) {
            ws.selNode = null; ws.selEdge = page to e.id
            gAct = GAct.NONE; invalidatePages(); return
        }
        gAct = GAct.NEW_NODE
    }

    private fun graphMove(p: FloatArray) {
        when (gAct) {
            GAct.MOVE_NODE -> gNode?.let { it.x = gNodeStart[0] + p[0] - gP0[0]; it.y = gNodeStart[1] + p[1] - gP0[1] }
            GAct.EDGE -> {
                gDraft = p
                gNode?.let { n ->
                    val d = hypot(p[0] - n.x, p[1] - n.y)
                    if (d > gFar) { gFar = d; gFarAngle = kotlin.math.atan2(p[1] - n.y, p[0] - n.x) }
                }
            }
            GAct.BEND -> {
                val e = gEdge ?: return
                val pg = ws.nb.pages[strokePage]
                val a = pg.node(e.from) ?: return; val b = pg.node(e.to) ?: return
                if (a.id == b.id) e.loopAngle = kotlin.math.atan2(p[1] - a.y, p[0] - a.x)
                else {
                    val dx = b.x - a.x; val dy = b.y - a.y
                    val len = max(1f, hypot(dx, dy))
                    val nx = -dy / len; val ny = dx / len
                    e.bend = (p[0] - (a.x + b.x) / 2) * nx + (p[1] - (a.y + b.y) / 2) * ny
                }
            }
            else -> {}
        }
        invalidatePages()
    }

    private fun addEdge(page: Int, a: GNode, b: GNode) {
        val pg = ws.nb.pages[page]
        if (pg.edges.any { it.from == a.id && it.to == b.id }) return
        val directed = ws.graphKind.directed
        val e = GEdge(java.util.UUID.randomUUID().toString().take(8), a.id, b.id, directed)
        if (a.id != b.id) {
            val rev = pg.edges.firstOrNull { it.from == b.id && it.to == a.id }
            if (rev != null && directed) { if (rev.bend == 0f) rev.bend = 28f; e.bend = 28f }
        } else e.loopAngle = gFarAngle
        pg.edges.add(e)
    }

    private fun graphUp(p: FloatArray?) {
        val page = strokePage
        val pg = ws.nb.pages[page]
        val before = gBefore ?: pg.graphSnapshot()
        when (gAct) {
            GAct.MOVE_NODE -> gNode?.let { if (it.x != gNodeStart[0] || it.y != gNodeStart[1]) ws.graphChanged(page, before) }
            GAct.BEND -> ws.graphChanged(page, before)
            GAct.EDGE -> {
                val n = gNode
                if (n != null && p != null) {
                    val target = nodeAt(pg, p[0], p[1])
                    when {
                        target === n && gFar > n.r * 1.6f -> { addEdge(page, n, n); ws.graphChanged(page, before) }
                        target === n -> { ws.selEdge = null; ws.selNode = page to n.id }
                        target != null -> { addEdge(page, n, target); ws.graphChanged(page, before) }
                        hypot(p[0] - n.x, p[1] - n.y) > n.r * 1.8f -> {
                            val nn = GNode(java.util.UUID.randomUUID().toString().take(8), p[0], p[1], n.r)
                            pg.nodes.add(nn)
                            addEdge(page, n, nn)
                            ws.graphChanged(page, before)
                        }
                    }
                }
            }
            GAct.NEW_NODE -> {
                if (p != null && hypot(p[0] - gP0[0], p[1] - gP0[1]) < 15f) {
                    if (ws.selNode != null || ws.selEdge != null) { ws.selNode = null; ws.selEdge = null }
                    else {
                        pg.nodes.add(GNode(java.util.UUID.randomUUID().toString().take(8), p[0], p[1], NODE_R))
                        ws.graphChanged(page, before)
                    }
                }
            }
            GAct.NONE -> {}
        }
        gAct = GAct.NONE; gDraft = null; gNode = null; gEdge = null
        invalidatePages()
    }

    // ================================================================ surligneur droit
    private fun canRecognize() = strokePen == Pen.HIGHLIGHTER || (!isPdf && strokePen == Pen.PEN)

    /** Aligne un segment presque horizontal (ou vertical) pour un surlignage net. */
    private fun snapLine(sh: Shape) {
        val (a, b) = sh.pts
        val ang = Math.toDegrees(kotlin.math.atan2((b[1] - a[1]).toDouble(), (b[0] - a[0]).toDouble())).let { abs(it) }
        if (ang < 6 || ang > 174) { val y = (a[1] + b[1]) / 2; a[1] = y; b[1] = y }
        else if (abs(ang - 90) < 6) { val x = (a[0] + b[0]) / 2; a[0] = x; b[0] = x }
    }

    private fun straightHighlight(page: Int, sh: Shape) {
        val (a, b) = sh.pts
        val len = hypot(b[0] - a[0], b[1] - a[1])
        val n = max(2, (len / 6f).toInt())
        val batch = androidx.ink.strokes.MutableStrokeInputBatch()
        for (k in 0..n) {
            val t = k / n.toFloat()
            batch.add(
                type = androidx.ink.brush.InputToolType.STYLUS,
                x = a[0] + (b[0] - a[0]) * t,
                y = a[1] + (b[1] - a[1]) * t,
                elapsedTimeMillis = (k * 8).toLong(),
            )
        }
        val stroke = Stroke(ws.brushFor(Pen.HIGHLIGHTER), batch)
        ws.addStroke(isPdf, page, InkItem(Pen.HIGHLIGHTER, stroke, floatArrayOf(a[0], a[1], b[0], b[1])))
    }

    // ================================================================ lasso et curseur de gomme
    private val lassoPts = ArrayList<Float>()
    private var lassoStart = floatArrayOf(0f, 0f)
    private var lassoD = floatArrayOf(0f, 0f)
    private val lassoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = 0xFF2F6FDE.toInt()
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }
    private val lassoFill = Paint().apply { color = 0x142F6FDE }
    private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f; color = 0xAA6F7685.toInt() }

    private fun lassoBox(l: Lasso): RectF { val b = lassoBounds(l); val pad = 14f / scale(); b.inset(-pad, -pad); return b }

    /** Matrice de dessin d'un trait : décalée s'il fait partie de la sélection qu'on déplace. */
    private fun matFor(i: Int, item: InkItem, m: Matrix): Matrix {
        val l = ws.lasso ?: return m
        if (l.page != i || (lassoD[0] == 0f && lassoD[1] == 0f) || l.strokes.none { it === item }) return m
        return Matrix(m).apply { preTranslate(lassoD[0], lassoD[1]) }
    }

    private fun drawOverlay(c: Canvas, i: Int) {
        drawSimple(c, i)
        val m = pageMatrix(i)
        if (mode == Mode.ERASE && strokePage == i && ws.eraseArea) eraserPos?.let { p ->
            val q = floatArrayOf(p[0], p[1]); m.mapPoints(q)
            c.drawCircle(q[0], q[1], ws.eraserR() * scale(), eraserPaint)
        }
        if (mode == Mode.LASSO && strokePage == i && lassoPts.size >= 4) {
            val path = android.graphics.Path()
            val q = FloatArray(lassoPts.size) { lassoPts[it] }; m.mapPoints(q)
            path.moveTo(q[0], q[1]); var k = 2
            while (k + 1 < q.size) { path.lineTo(q[k], q[k + 1]); k += 2 }
            path.close()
            c.drawPath(path, lassoFill); c.drawPath(path, lassoPaint)
        }
        val l = ws.lasso
        if (l != null && l.page == i) {
            val b = lassoBox(l); b.offset(lassoD[0], lassoD[1])
            val sb = RectF(b); m.mapRect(sb)
            c.drawRect(sb, lassoFill); c.drawRect(sb, lassoPaint)
            if (lassoD[0] != 0f || lassoD[1] != 0f) {
                // Aperçu du déplacement des formes, captures et nœuds
                val mm = Matrix(m).apply { preTranslate(lassoD[0], lassoD[1]) }
                for (sh in l.shapes) drawShape(c, sh, mm, 0xFF2F6FDE.toInt())
                for (im in l.images) { val r = RectF(im.x, im.y, im.x + im.w, im.y + im.h); mm.mapRect(r); c.drawRect(r, lassoPaint) }
                for (n in l.nodes) { val q = floatArrayOf(n.x, n.y); mm.mapPoints(q); c.drawCircle(q[0], q[1], n.r * scale(), lassoPaint) }
            }
        }
    }

    // ================================================================ tracé simple (encre électronique)
    private var simpleBatch: androidx.ink.strokes.MutableStrokeInputBatch? = null
    private var simpleBrush: androidx.ink.brush.Brush? = null
    private var simpleT0 = 0L
    private var simpleLast: FloatArray? = null
    private val simplePath = android.graphics.Path()
    private val simplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    private fun addSimple(p: FloatArray, pressure: Float, time: Long) {
        val b = simpleBatch ?: return
        val l = simpleLast
        if (l != null && l[0] == p[0] && l[1] == p[1]) return
        b.add(
            type = androidx.ink.brush.InputToolType.STYLUS, x = p[0], y = p[1],
            elapsedTimeMillis = max(0L, time - simpleT0),
            pressure = pressure.coerceIn(0f, 1f),
        )
        simpleLast = p
    }

    /** Trait en cours, dessiné directement (sans le rendu basse latence, mal géré par l'encre électronique). */
    private fun drawSimple(c: Canvas, i: Int) {
        if (simpleBatch == null || strokePage != i) return
        val br = simpleBrush ?: return
        simplePaint.color = br.colorIntArgb
        simplePaint.strokeWidth = br.size * (if (strokePen == Pen.HIGHLIGHTER) 1f else 0.8f)
        c.save(); c.concat(pageMatrix(i)); c.drawPath(simplePath, simplePaint); c.restore()
    }

    // ================================================================ graphes de fonctions
    private class PlotDrag(val plot: app.carnetduo.data.Plot, val start: FloatArray, val from: RectF, val resize: Boolean, val before: PageSnap) { var moved = false }
    private var plotDrag: PlotDrag? = null
}
