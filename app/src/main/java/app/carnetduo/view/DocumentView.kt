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
import app.carnetduo.data.InkItem
import app.carnetduo.data.NOTE_ASPECT
import app.carnetduo.data.NoteImage
import app.carnetduo.data.PAGE_W
import app.carnetduo.data.Pen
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
        scroller.startScroll(sx.toInt(), sy.toInt(), 0, (target.coerceIn(0f, maxY) - sy).toInt(), 450)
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
    private val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE0703A.toInt() }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 26f }
    private val numText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6F7685.toInt(); textSize = 24f; textAlign = Paint.Align.RIGHT }
    private val snipFill = Paint().apply { color = 0x22E0703A }
    private val viewRect = RectF()

    private inner class PagesView(c: Context) : View(c) {
        override fun onDraw(c: Canvas) {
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
                if (pg == i) for (h in handles(sh)) {
                    val q = floatArrayOf(h[0], h[1]); m.mapPoints(q)
                    c.drawCircle(q[0], q[1], 15f, handleRing); c.drawCircle(q[0], q[1], 11f, handle)
                }
            }
            c.restore()
        }

        private fun drawStrokes(c: Canvas, i: Int, r: RectF, list: List<InkItem>) {
            if (list.isEmpty()) return
            val m = pageMatrix(i)
            c.save()
            c.clipRect(r)
            for (it in list) if (it.pen == Pen.HIGHLIGHTER) ws.drawInk(c, it.stroke, m)
            for (it in list) if (it.pen == Pen.PEN) ws.drawInk(c, it.stroke, m)
            c.restore()
        }
    }

    // ================================================================ entrées
    private enum class Mode { INK, ERASE, SNIP, MOVE, RESIZE, SHAPE_NEW, SHAPE_MOVE, SHAPE_HANDLE }
    private var newShape: Shape? = null
    private var holdShape: Shape? = null
    private var editShape: Shape? = null
    private var editBefore: List<FloatArray> = emptyList()
    private var editHandle = -1
    private val erasedShapes = ArrayList<Pair<Shape, Int>>()
    private var holdAnchor = floatArrayOf(0f, 0f)
    private val holdCheck = Runnable {
        if (mode == Mode.INK && !isPdf && strokePen == Pen.PEN && holdShape == null && ws.recognizeShapes) {
            holdShape = recognize(poly.toFloatArray(), ws.shapeColor(), ws.shapeWidth())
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
                strokeId = inProgress.startStroke(ev, stylusId, ws.brushFor(strokePen), toWorld, Matrix())
                poly.clear(); poly.add(p[0]); poly.add(p[1])
                holdAnchor = p; holdShape = null
                if (!isPdf && strokePen == Pen.PEN) postDelayed(holdCheck, 700)
            }
            Tool.ERASER -> { mode = Mode.ERASE; erased.clear(); erasedShapes.clear(); eraseAt(page, p[0], p[1]) }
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
                if (isPdf) { stylusId = -1; return }
                if (grabShape(page, p)) return
                val img = ws.nb.pages[page].images.lastOrNull { it.contains(p[0], p[1]) }
                    ?: ws.nb.pages[page].images.lastOrNull { hypot(p[0] - (it.x + it.w), p[1] - (it.y + it.h)) < 30f }
                if (img == null) { ws.select(null); ws.selectShape(null); stylusId = -1; return }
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
                val id = strokeId ?: return
                val predicted = predictor.predict()
                try { inProgress.addToStroke(ev, stylusId, id, predicted) } finally { predicted?.recycle() }
                for (h in 0..ev.historySize) {
                    val x = if (h < ev.historySize) ev.getHistoricalX(idx, h) else ev.getX(idx)
                    val y = if (h < ev.historySize) ev.getHistoricalY(idx, h) else ev.getY(idx)
                    val p = toPage(strokePage, x, y)
                    val n = poly.size
                    if (hypot(p[0] - poly[n - 2], p[1] - poly[n - 1]) > 2f) { poly.add(p[0]); poly.add(p[1]) }
                    if (hypot(p[0] - holdAnchor[0], p[1] - holdAnchor[1]) > 6f / scale() + 3f) {
                        holdAnchor = p
                        removeCallbacks(holdCheck)
                        if (holdShape != null) { holdShape = null; invalidatePages() }
                        if (!isPdf && strokePen == Pen.PEN) postDelayed(holdCheck, 700)
                    }
                }
            }
            Mode.ERASE -> {
                for (h in 0..ev.historySize) {
                    val x = if (h < ev.historySize) ev.getHistoricalX(idx, h) else ev.getX(idx)
                    val y = if (h < ev.historySize) ev.getHistoricalY(idx, h) else ev.getY(idx)
                    val p = toPage(strokePage, x, y)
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
            Mode.SHAPE_HANDLE -> {
                val sh = editShape ?: return
                val p = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                moveHandle(sh, editHandle, p[0], p[1])
                if (sh.kind == ShapeKind.RECT || sh.kind == ShapeKind.ELLIPSE) { sh.normalize(); editHandle = handleIndexAfter(sh, p[0], p[1]) }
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
            Mode.INK -> strokeId?.let { id ->
                removeCallbacks(holdCheck)
                val hs = holdShape
                holdShape = null
                if (cancel) inProgress.cancelStroke(id, ev)
                else if (hs != null) {
                    inProgress.cancelStroke(id, ev)
                    ws.addShape(strokePage, hs)
                } else {
                    pendingStrokes[id] = Triple(strokePage, strokePen, poly.toFloatArray())
                    inProgress.finishStroke(ev, stylusId, id)
                }
            }
            Mode.ERASE -> {
                ws.removeStrokes(isPdf, strokePage, ArrayList(erased))
                if (!isPdf) ws.removeShapes(strokePage, ArrayList(erasedShapes))
            }
            Mode.SHAPE_NEW -> {
                val sh = newShape
                newShape = null
                if (sh != null && !cancel) {
                    val (a, b) = sh.pts
                    if (hypot(a[0] - b[0], a[1] - b[1]) > 8f) { sh.normalize(); ws.addShape(strokePage, sh); ws.selectShape(strokePage to sh) }
                }
            }
            Mode.SHAPE_MOVE, Mode.SHAPE_HANDLE -> editShape?.let { ws.shapeEdited(it, editBefore) }
            Mode.SNIP -> if (!cancel) {
                val idx = ev.findPointerIndex(stylusId)
                if (idx >= 0) snip1 = toPage(strokePage, ev.getX(idx), ev.getY(idx))
                android.util.Log.i("CarnetDuo", "capture page=$strokePage rect=${snipRect()}")
                ws.makeSnip(strokePage, snipRect())
            }
            Mode.MOVE, Mode.RESIZE -> moveImg?.let { ws.moveImage(it, moveFrom) }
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

    private fun eraseAt(page: Int, x: Float, y: Float) {
        val list = ws.strokesOf(isPdf, page)
        var changed = false
        for (i in list.indices.reversed()) {
            if (list[i].hit(x, y, 12f)) { erased.add(list[i] to i); list.removeAt(i); changed = true }
        }
        if (!isPdf) {
            val shapes = ws.nb.pages[page].shapes
            for (i in shapes.indices.reversed()) {
                if (distToOutline(shapes[i], x, y) < 12f + shapes[i].width / 2) {
                    erasedShapes.add(shapes[i] to i); shapes.removeAt(i); changed = true
                }
            }
        }
        if (changed) invalidatePages()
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
                } else if (!zoomed && gMax == 1) {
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
}
