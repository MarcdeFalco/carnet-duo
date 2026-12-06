package app.carnetduo.onyx

import android.graphics.Rect
import android.view.View
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.RawInputCallback
import com.onyx.android.sdk.pen.TouchHelper
import com.onyx.android.sdk.pen.data.TouchPointList
import com.onyx.android.sdk.pen.style.StrokeStyle

/** Point brut du stylet Boox, en coordonnées de la vue hôte : x, y, pression 0..1, temps (ms). */
class RawPt(val x: Float, val y: Float, val p: Float, val t: Long)

/**
 * Écriture basse latence des liseuses Onyx Boox (même principe que l'appli Notable) :
 * le contrôleur e-ink dessine le trait lui-même pendant le geste, et l'appli reçoit
 * les points à la fin pour les enregistrer et redessiner proprement.
 */
class OnyxPen(
    private val host: View,
    private val onStroke: (List<RawPt>) -> Unit,
    private val onErase: (List<RawPt>) -> Unit,
) {
    private val maxP = runCatching { EpdController.getMaxTouchPressure() }.getOrDefault(4096f).let { if (it <= 0f) 4096f else it }
    private var opened = false
    private var enabled = false
    private var rects: List<Rect> = emptyList()
    private var excl: List<Rect> = emptyList()

    private fun conv(l: List<TouchPoint>) = l.map { RawPt(it.x, it.y, (it.pressure / maxP).coerceIn(0f, 1f), it.timestamp) }

    private val callback = object : RawInputCallback() {
        override fun onBeginRawDrawing(b: Boolean, p: TouchPoint?) {}
        override fun onEndRawDrawing(b: Boolean, p: TouchPoint?) {}
        override fun onRawDrawingTouchPointMoveReceived(p: TouchPoint?) {}
        override fun onRawDrawingTouchPointListReceived(list: TouchPointList?) {
            val pts = list?.points?.let { conv(it) } ?: return
            host.post { onStroke(pts) }
        }
        override fun onBeginRawErasing(b: Boolean, p: TouchPoint?) {}
        override fun onEndRawErasing(b: Boolean, p: TouchPoint?) {}
        override fun onRawErasingTouchPointMoveReceived(p: TouchPoint?) {}
        override fun onRawErasingTouchPointListReceived(list: TouchPointList?) {
            val pts = list?.points?.let { conv(it) } ?: return
            host.post { onErase(pts) }
        }
    }

    private val helper: TouchHelper by lazy { TouchHelper.create(host, callback) }

    private var desired = false
    private var paused = 0

    private fun apply() {
        if (!opened) return
        val want = desired && paused == 0
        if (want != enabled) { helper.setRawDrawingEnabled(want); enabled = want }
    }

    /** Zones où le stylet écrit (coordonnées de la vue hôte), style du trait, actif ou non. */
    fun update(zones: List<Rect>, excludes: List<Rect>, active: Boolean, widthPx: Float, color: Int, highlighter: Boolean) {
        if (zones != rects || excludes != excl || !opened) {
            if (opened) { helper.setRawDrawingEnabled(false); helper.closeRawDrawing() }
            rects = zones; excl = excludes
            opened = false; enabled = false
            if (zones.isEmpty()) return
            helper.setLimitRect(zones.toMutableList())
            helper.setExcludeRect(excludes)
            helper.openRawDrawing()
            opened = true
        }
        helper.setStrokeStyle(if (highlighter) StrokeStyle.MARKER else StrokeStyle.PENCIL)
        helper.setStrokeWidth(widthPx)
        helper.setStrokeColor(color)
        desired = active
        apply()
    }

    /** Coupe l'écriture brute pendant qu'un menu ou une fenêtre est ouvert. */
    fun pause(p: Boolean) { paused = (paused + if (p) 1 else -1).coerceAtLeast(0); apply() }

    /** Après un trait : relâche l'écran figé pour laisser l'appli redessiner, puis réactive. */
    fun refresh(redraw: () -> Unit) {
        if (!enabled) { redraw(); return }
        helper.setRawDrawingEnabled(false); enabled = false
        redraw()
        host.postDelayed({ apply() }, 60)
    }

    fun close() {
        runCatching { if (opened) { helper.setRawDrawingEnabled(false); helper.closeRawDrawing() } }
        opened = false; enabled = false
    }
}
