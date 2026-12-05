package app.carnetduo.view

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import app.carnetduo.data.Paper

private val fill = Paint().apply { color = 0xFFFFFDF8.toInt() }
private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB8C2D3.toInt() }

/** Dessine le fond d'une page de notes dans le rectangle [r] (coordonnées écran). */
fun drawPaper(c: Canvas, paper: Paper, r: RectF, clip: RectF? = null) {
    c.drawRect(r, fill)
    val w = r.width(); val h = r.height()
    line.strokeWidth = (w / 1100f).coerceAtLeast(1f)
    val top = clip?.top?.coerceAtLeast(r.top) ?: r.top
    val bottom = clip?.bottom?.coerceAtMost(r.bottom) ?: r.bottom
    fun hLines(step: Float, start: Float, x0: Float, color: Int) {
        line.color = color
        var y = r.top + start
        if (y < top) y += kotlin.math.floor((top - y) / step) * step
        while (y < bottom && y < r.bottom - 1) { c.drawLine(r.left + x0, y, r.right, y, line); y += step }
    }
    fun vLines(step: Float, start: Float, color: Int) {
        line.color = color
        var x = r.left + start
        while (x < r.right) { c.drawLine(x, top, x, bottom, line); x += step }
    }
    when (paper) {
        Paper.LINES -> {
            val step = w * 0.038f
            hLines(step, step * 3, 0f, 0xFFC9D6EA.toInt())
            line.color = 0xFFEFB4B4.toInt(); c.drawLine(r.left + w * 0.12f, top, r.left + w * 0.12f, bottom, line)
        }
        Paper.GRID -> {
            val step = w / 42f
            hLines(step, step, 0f, 0xFFDBE3EF.toInt()); vLines(step, step, 0xFFDBE3EF.toInt())
        }
        Paper.SEYES -> {
            val big = w * 0.038f; val small = big / 4f
            hLines(small, small, w * 0.12f, 0xFFE3E6F3.toInt())
            hLines(big, big * 2, 0f, 0xFFA9B6DD.toInt())
            vLines(big, w * 0.12f + big, 0xFFA9B6DD.toInt())
            line.color = 0xFFE99A9A.toInt(); c.drawLine(r.left + w * 0.12f, top, r.left + w * 0.12f, bottom, line)
        }
        Paper.DOTS -> {
            val step = w / 42f
            val rad = (w / 900f).coerceAtLeast(1f)
            var y = r.top + step
            if (y < top) y += kotlin.math.floor((top - y) / step) * step
            while (y < bottom) {
                var x = r.left + step
                while (x < r.right) { c.drawCircle(x, y, rad, dot); x += step }
                y += step
            }
        }
        Paper.BLANK -> {}
    }
}
