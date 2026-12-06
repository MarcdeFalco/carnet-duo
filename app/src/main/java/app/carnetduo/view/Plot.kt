package app.carnetduo.view

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.carnetduo.data.Plot
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

// ======================================================================== analyse d'expressions

/** Analyse une expression en x : + - * / ^, parenthèses, multiplication implicite (2x, 3sin(x)), fonctions usuelles, pi, e. */
class Expr private constructor(private val f: (Double) -> Double) {
    fun eval(x: Double): Double = try { f(x) } catch (_: Exception) { Double.NaN }

    companion object {
        fun parse(src: String): Expr = Expr(Parser(normalize(src)).parseAll())

        private fun normalize(s: String) = s.lowercase()
            .replace("²", "^2").replace("³", "^3").replace("×", "*").replace("·", "*").replace("÷", "/")
            .replace("−", "-").replace("π", "pi").replace("√", "sqrt").replace(",", ".")
            .let { if (it.contains("=")) it.substringAfter("=") else it }
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i] == ' ') i++ }
        fun peek(): Char? { ws(); return s.getOrNull(i) }
        fun eat(c: Char): Boolean { if (peek() == c) { i++; return true }; return false }

        fun parseAll(): (Double) -> Double {
            val e = sum()
            if (peek() != null) throw IllegalArgumentException("Caractère inattendu « ${s[i]} »")
            return e
        }
        fun sum(): (Double) -> Double {
            var a = prod()
            while (true) {
                a = when {
                    eat('+') -> { val l = a; val r = prod(); { x: Double -> l(x) + r(x) } }
                    eat('-') -> { val l = a; val r = prod(); { x: Double -> l(x) - r(x) } }
                    else -> return a
                }
            }
        }
        fun startsFactor(c: Char?) = c != null && (c.isLetterOrDigit() || c == '(' || c == '.')
        fun prod(): (Double) -> Double {
            var a = unary()
            while (true) {
                val c = peek()
                a = when {
                    eat('*') -> { val l = a; val r = unary(); { x: Double -> l(x) * r(x) } }
                    eat('/') -> { val l = a; val r = unary(); { x: Double -> l(x) / r(x) } }
                    startsFactor(c) -> { val l = a; val r = power(); { x: Double -> l(x) * r(x) } }
                    else -> return a
                }
            }
        }
        fun unary(): (Double) -> Double = when {
            eat('-') -> { val a = unary(); { x: Double -> -a(x) } }
            eat('+') -> unary()
            else -> power()
        }
        fun power(): (Double) -> Double {
            val b = atom()
            if (eat('^')) { val e = unary(); return { x: Double -> b(x).pow(e(x)) } }
            return b
        }
        fun atom(): (Double) -> Double {
            val c = peek() ?: throw IllegalArgumentException("Expression incomplète")
            if (eat('(')) { val e = sum(); if (!eat(')')) throw IllegalArgumentException("Parenthèse fermante manquante"); return e }
            if (eat('|')) { val e = sum(); if (!eat('|')) throw IllegalArgumentException("Barre | manquante"); return { x: Double -> abs(e(x)) } }
            if (c.isDigit() || c == '.') {
                val st = i
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                val v = s.substring(st, i).toDouble()
                return { _: Double -> v }
            }
            if (c.isLetter()) {
                val st = i
                while (i < s.length && s[i].isLetter()) i++
                var name = s.substring(st, i)
                // « xsin » ou « pix » : découpe les noms collés
                val known = listOf("asin", "acos", "atan", "sinh", "cosh", "tanh", "sin", "cos", "tan", "exp", "ln", "log", "sqrt", "abs", "floor", "ceil", "sign", "pi", "e", "x")
                if (name !in known) {
                    val pre = known.firstOrNull { name.startsWith(it) } ?: throw IllegalArgumentException("Nom inconnu « $name »")
                    i = st + pre.length; name = pre
                }
                return when (name) {
                    "x" -> { x: Double -> x }
                    "pi" -> { _: Double -> Math.PI }
                    "e" -> { _: Double -> Math.E }
                    else -> {
                        val arg = if (peek() == '(') atom() else power()
                        val fn: (Double) -> Double = when (name) {
                            "sin" -> Math::sin; "cos" -> Math::cos; "tan" -> Math::tan
                            "asin" -> Math::asin; "acos" -> Math::acos; "atan" -> Math::atan
                            "sinh" -> Math::sinh; "cosh" -> Math::cosh; "tanh" -> Math::tanh
                            "exp" -> Math::exp; "ln" -> Math::log; "log" -> Math::log10
                            "sqrt" -> Math::sqrt; "abs" -> { v: Double -> abs(v) }; "floor" -> Math::floor
                            "ceil" -> Math::ceil; "sign" -> Math::signum
                            else -> throw IllegalArgumentException("Fonction inconnue « $name »")
                        }
                        { x: Double -> fn(arg(x)) }
                    }
                }
            }
            throw IllegalArgumentException("Caractère inattendu « $c »")
        }
    }
}

/** Message d'erreur si l'expression est invalide, sinon null. */
fun exprError(src: String): String? = try { Expr.parse(src); null } catch (e: Exception) { e.message ?: "Expression invalide" }

// ======================================================================== rendu

val PLOT_COLORS = intArrayOf(0xFF2457C5.toInt(), 0xFFC62F2F.toInt(), 0xFF1D8A4C.toInt(), 0xFF8A3FC4.toInt(), 0xFFE07A1F.toInt())
val PLOT_COLORS_EINK = intArrayOf(0xFF000000.toInt(), 0xFF555555.toInt(), 0xFF888888.toInt(), 0xFF333333.toInt(), 0xFF777777.toInt())

private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1B1F3B.toInt(); strokeWidth = 1.6f; style = Paint.Style.STROKE }
private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x221B1F3B; strokeWidth = 0.8f; style = Paint.Style.STROKE }
private val tickText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4A5060.toInt(); textSize = 13f }
private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.6f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
private val bgPaint = Paint().apply { color = 0xF2FFFFFF.toInt() }

private fun niceStep(range: Double, target: Int): Double {
    val raw = range / target
    val p = 10.0.pow(floor(log10(raw)))
    val m = raw / p
    return p * when { m < 1.5 -> 1.0; m < 3.5 -> 2.0; m < 7.5 -> 5.0; else -> 10.0 }
}

private fun fmt(v: Double): String {
    val r = if (abs(v) < 1e-9) 0.0 else v
    return if (abs(r - Math.rint(r)) < 1e-9) r.toLong().toString() else "%.2f".format(r).trimEnd('0').trimEnd('.', ',')
}

/** Plage verticale automatique (percentiles pour ignorer les asymptotes). */
fun autoRange(p: Plot): Pair<Double, Double> {
    val vals = ArrayList<Double>()
    for (src in p.exprs) {
        val e = runCatching { Expr.parse(src) }.getOrNull() ?: continue
        for (k in 0..200) { val v = e.eval(p.xmin + (p.xmax - p.xmin) * k / 200); if (v.isFinite()) vals.add(v) }
    }
    if (vals.isEmpty()) return -5.0 to 5.0
    vals.sort()
    var lo = vals[(vals.size * 0.03).toInt()]; var hi = vals[((vals.size - 1) * 0.97).toInt()]
    if (hi - lo < 1e-6) { lo -= 1; hi += 1 }
    val pad = (hi - lo) * 0.1
    return (lo - pad) to (hi + pad)
}

fun drawPlot(c: Canvas, p: Plot, m: Matrix, eInk: Boolean, hand: Boolean) {
    c.save(); c.concat(m)
    val r = RectF(p.x, p.y, p.x + p.w, p.y + p.h)
    c.drawRect(r, bgPaint)
    c.clipRect(r)
    val (ymin, ymax) = if (p.autoY) autoRange(p) else p.ymin to p.ymax
    val sx = p.w / (p.xmax - p.xmin); val sy = p.h / (ymax - ymin)
    fun px(x: Double) = (p.x + (x - p.xmin) * sx).toFloat()
    fun py(y: Double) = (p.y + p.h - (y - ymin) * sy).toFloat()
    val stepX = niceStep(p.xmax - p.xmin, 8); val stepY = niceStep(ymax - ymin, 6)
    // Quadrillage
    if (p.grid) {
        var gx = Math.ceil(p.xmin / stepX) * stepX
        while (gx <= p.xmax) { c.drawLine(px(gx), r.top, px(gx), r.bottom, gridPaint); gx += stepX }
        var gy = Math.ceil(ymin / stepY) * stepY
        while (gy <= ymax) { c.drawLine(r.left, py(gy), r.right, py(gy), gridPaint); gy += stepY }
    }
    // Axes (au bord si 0 hors du cadre)
    val ax = py(0.0).coerceIn(r.top + 1f, r.bottom - 1f)
    val ay = px(0.0).coerceIn(r.left + 1f, r.right - 1f)
    strokeMaybeRough(c, Path().apply { moveTo(r.left, ax); lineTo(r.right, ax) }, axisPaint, hand, 11)
    strokeMaybeRough(c, Path().apply { moveTo(ay, r.bottom); lineTo(ay, r.top) }, axisPaint, hand, 13)
    // Flèches des axes
    c.drawLine(r.right - 10f, ax - 5f, r.right, ax, axisPaint); c.drawLine(r.right - 10f, ax + 5f, r.right, ax, axisPaint)
    c.drawLine(ay - 5f, r.top + 10f, ay, r.top, axisPaint); c.drawLine(ay + 5f, r.top + 10f, ay, r.top, axisPaint)
    // Graduations
    var tx = Math.ceil(p.xmin / stepX) * stepX
    while (tx <= p.xmax) {
        if (abs(tx) > stepX / 2) { val x = px(tx); c.drawLine(x, ax - 4f, x, ax + 4f, axisPaint); c.drawText(fmt(tx), x - 6f, (ax + 17f).coerceAtMost(r.bottom - 3f), tickText) }
        tx += stepX
    }
    var ty = Math.ceil(ymin / stepY) * stepY
    while (ty <= ymax) {
        if (abs(ty) > stepY / 2) { val y = py(ty); c.drawLine(ay - 4f, y, ay + 4f, y, axisPaint); c.drawText(fmt(ty), (ay + 7f).coerceAtMost(r.right - 30f), y + 5f, tickText) }
        ty += stepY
    }
    // Courbes
    val colors = if (eInk) PLOT_COLORS_EINK else PLOT_COLORS
    p.exprs.forEachIndexed { k, src ->
        val e = runCatching { Expr.parse(src) }.getOrNull() ?: return@forEachIndexed
        curvePaint.color = colors[k % colors.size]
        val path = Path()
        var pen = false
        var lastY = 0f
        val n = (p.w * 1.5f).toInt().coerceIn(200, 2000)
        for (i in 0..n) {
            val xv = p.xmin + (p.xmax - p.xmin) * i / n
            val yv = e.eval(xv)
            if (!yv.isFinite()) { pen = false; continue }
            val X = px(xv); val Y = py(yv).coerceIn(r.top - p.h, r.bottom + p.h)
            if (pen && abs(Y - lastY) > p.h * 0.9f) pen = false // asymptote verticale
            if (pen) path.lineTo(X, Y) else path.moveTo(X, Y)
            pen = true; lastY = Y
        }
        strokeMaybeRough(c, path, curvePaint, hand, 101 + k * 17 + src.hashCode())
        // Légende
        c.drawText("y = $src", r.left + 8f, r.top + 18f + 17f * k, Paint(tickText).apply { color = curvePaint.color; isFakeBoldText = true })
    }
    c.restore()
}
