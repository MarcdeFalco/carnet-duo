package app.carnetduo.view

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors

/** Rendu des pages PDF en arrière-plan avec cache de bitmaps. */
class PdfSource(file: File) {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(fd)
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val pending = HashSet<Int>()
    private var closed = false

    val pageCount = renderer.pageCount
    /** Rapport hauteur / largeur de chaque page. */
    val aspects: FloatArray
    /** Largeur de chaque page en points PDF. */
    val widthsPt: FloatArray

    private val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt()) {
        override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
    }

    init {
        aspects = FloatArray(pageCount)
        widthsPt = FloatArray(pageCount)
        synchronized(renderer) {
            for (i in 0 until pageCount) renderer.openPage(i).use {
                aspects[i] = it.height.toFloat() / it.width
                widthsPt[i] = it.width.toFloat()
            }
        }
    }

    fun cached(page: Int): Bitmap? = cache.get(page)

    /** Demande une version de la page d'au moins [widthPx] pixels de large. */
    fun request(page: Int, widthPx: Int, onReady: () -> Unit) {
        val w = widthPx.coerceIn(200, 3000)
        val have = cache.get(page)
        if (have != null && have.width >= w * 0.85f && have.width <= w * 1.6f) return
        synchronized(pending) { if (!pending.add(page)) return }
        exec.execute {
            try {
                if (closed) return@execute
                val bmp = renderRegion(page, 0f, 0f, 1f, aspects[page], w)
                if (bmp != null) main.post { if (!closed) { cache.put(page, bmp); onReady() } }
            } finally {
                synchronized(pending) { pending.remove(page) }
            }
        }
    }

    /**
     * Rend une région de la page, en fractions de la largeur (x, y, w, h), sur [outW] pixels de large.
     * Appelable depuis n'importe quel fil.
     */
    fun renderRegion(page: Int, x: Float, y: Float, w: Float, h: Float, outW: Int): Bitmap? = synchronized(renderer) {
        if (closed) return null
        val outH = (outW * h / w).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        renderer.openPage(page).use { p ->
            val k = outW / (w * p.width)          // pixels par point PDF
            val m = Matrix().apply {
                setScale(k, k)
                postTranslate(-x * p.width * k, -y * p.width * k)
            }
            p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
        bmp
    }

    fun close() {
        closed = true
        exec.execute {
            synchronized(renderer) { runCatching { renderer.close(); fd.close() } }
        }
        exec.shutdown()
        cache.evictAll()
    }
}
