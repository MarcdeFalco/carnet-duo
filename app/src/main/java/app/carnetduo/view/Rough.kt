package app.carnetduo.view

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import kotlin.math.floor
import kotlin.math.max

/** Bruit 1D lisse et déterministe (même graine → même tracé à chaque affichage). */
private fun hash(i: Int, seed: Int): Float {
    var h = i * 374761393 + seed * 668265263
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h and 0xFFFF) / 32767.5f - 1f
}

private fun noise(t: Float, seed: Int): Float {
    val i = floor(t).toInt(); val f = t - i
    val u = f * f * (3 - 2 * f)
    return hash(i, seed) * (1 - u) + hash(i + 1, seed) * u
}

private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

/**
 * Trace [path] façon main levée : léger tremblé perpendiculaire, épaisseur qui varie,
 * extrémités qui dépassent un peu. Le hasard dépend de [seed] : le dessin reste stable.
 */
fun drawRough(c: Canvas, path: Path, paint: Paint, seed: Int) {
    val w = paint.strokeWidth
    val amp = 0.9f + w * 0.35f
    val pm = PathMeasure(path, false)
    val pos = FloatArray(2); val tan = FloatArray(2)
    segPaint.color = paint.color
    val dash = if (paint.pathEffect != null) floatArrayOf(w * 3f + 6f, w * 2.5f + 6f) else null
    var contour = 0
    do {
        val len = pm.length
        if (len < 0.5f) { contour++; continue }
        val step = 2.5f
        val n = max(2, (len / step).toInt())
        var lx = 0f; var ly = 0f
        val s = seed * 31 + contour * 7
        for (k in 0..n) {
            val d = len * k / n
            pm.getPosTan(d, pos, tan)
            val t = d / 38f
            val off = noise(t, s) * amp + noise(t * 3.1f, s + 5) * amp * 0.35f
            val x = pos[0] - tan[1] * off; val y = pos[1] + tan[0] * off
            if (k > 0 && (dash == null || d % (dash[0] + dash[1]) < dash[0])) {
                segPaint.strokeWidth = w * (0.82f + 0.32f * (noise(d / 23f, s + 11) * 0.5f + 0.5f))
                c.drawLine(lx, ly, x, y, segPaint)
            }
            lx = x; ly = y
        }
        contour++
    } while (pm.nextContour())
}

fun strokeMaybeRough(c: Canvas, path: Path, paint: Paint, hand: Boolean, seed: Int) {
    if (hand) drawRough(c, path, paint, seed) else c.drawPath(path, paint)
}
