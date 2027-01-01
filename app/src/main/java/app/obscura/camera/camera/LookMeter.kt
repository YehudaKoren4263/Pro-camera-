package app.obscura.camera.camera

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * A light meter that reads the scene through the look.
 *
 * A preset is a fixed recipe: it was built on a picture with a certain exposure, and on a
 * brighter or darker scene the same recipe burns the sky or buries the shadows. The camera's
 * own meter cannot know that, it measures the scene before the look. This one tries the
 * exposures the sensor could still take, passes each through the look, and picks the one where
 * the finished picture keeps the brightness the look was built to have without losing detail.
 * The correction is made in the exposure itself, before the photo exists.
 */
object LookMeter {
    const val MIN_EV = -1.5f
    const val MAX_EV = 0.67f
    private val LIN = FloatArray(256) { (it / 255f).pow(2.2f) }

    /**
     * Exposure correction in stops for [look], given the small viewfinder image [px] (before the
     * look) taken while a correction of [current] stops was already active. Multiples of 1/3.
     */
    fun suggest(px: IntArray, w: Int, h: Int, look: Look, current: Float): Float {
        if (look.isNeutral || px.size < w * h || w < 8 || h < 8) return 0f
        val lut = look.lut
        val steps = Math.round((MAX_EV - MIN_EV) * 3)
        // What the scene looks like without our correction, and its mid brightness.
        val base = stats(px, w, h, null, -current)
        val intent = PresetImport.grey(lut, 0.46f) - 0.46f
        val target = (base.mean + intent.coerceIn(-0.12f, 0.1f)).coerceIn(0.03f, 0.75f)
        var best = 0f; var cost = Float.MAX_VALUE
        for (k in 0..steps) {
            val ev = MIN_EV + k / 3f
            val s = stats(px, w, h, lut, ev - current)
            val burnt = (s.high - base.high).coerceAtLeast(0f); val buried = (s.low - base.low).coerceAtLeast(0f)
            val dm = (s.mean - target) / 0.13f
            val c = dm * dm + sq(burnt / 0.035f) + sq(buried / 0.16f) + sq(ev / (if (ev > 0) 0.9f else 1.4f))
            if (c < cost - 1e-4f || (abs(c - cost) <= 1e-4f && abs(ev) < abs(best))) { cost = c; best = ev }
        }
        return Math.round(best * 3) / 3f
    }

    private class Stats(val mean: Float, val high: Float, val low: Float)

    private fun stats(px: IntArray, w: Int, h: Int, lut: Lut?, ev: Float): Stats {
        // The step that the exposure change makes on display values, as a table.
        val g = 2f.pow(ev); val t = IntArray(256) { ((LIN[it] * g).coerceAtMost(1f).pow(1 / 2.2f) * 255f + 0.5f).toInt() }
        var sum = 0f; var wsum = 0f; var hi = 0f; var lo = 0f
        var y = 1
        while (y < h) {
            var x = 1
            while (x < w) {
                val p = px[y * w + x]
                var q = (0xFF shl 24) or (t[(p shr 16) and 0xFF] shl 16) or (t[(p shr 8) and 0xFF] shl 8) or t[p and 0xFF]
                if (lut != null) q = lut.apply(q)
                val l = (0.2126f * ((q shr 16) and 0xFF) + 0.7152f * ((q shr 8) and 0xFF) + 0.0722f * (q and 0xFF)) / 255f
                val wt = 1.15f - 0.75f * hypot(x / w.toFloat() - 0.5f, y / h.toFloat() - 0.5f)
                sum += l * wt; wsum += wt
                if (l > 0.965f) hi += wt else if (l < 0.03f) lo += wt
                x += 3
            }
            y += 3
        }
        return Stats(sum / wsum, hi / wsum, lo / wsum)
    }

    private fun sq(v: Float) = v * v

    /** Keeps the meter calm: a new value counts only when two readings in a row agree on it. */
    class Smoother {
        private var candidate = 0f; private var value = 0f
        fun next(v: Float): Float {
            if (abs(v - value) < 0.3f) { candidate = value; return value }
            if (abs(v - candidate) < 0.35f && candidate != value) value = v
            candidate = v
            return value
        }
        fun reset(v: Float = 0f) { candidate = v; value = v }
    }
}

/**
 * Colour agreement between the lenses. Each lens has its own sensor and filters, so the same
 * wall shifts colour when the lens changes. Right after a lens switch both lenses have just
 * seen the same scene: the centre they share is compared, and the newer lens learns the gains
 * that bring it to the other's colour. If the two pictures do not match (the phone moved), the
 * measurement is thrown away.
 */
object LensMatch {
    const val LIMIT = 0.10f

    /** Gains (r, g, b) that make [b] look like [a]; zooms are total, relative to the main lens. Null = not comparable. */
    fun gains(a: IntArray, zoomA: Float, b: IntArray, zoomB: Float, w: Int, h: Int): FloatArray? {
        if (a.size < w * h || b.size < w * h || zoomA <= 0f || zoomB <= 0f) return null
        val z = maxOf(zoomA, zoomB)
        val ga = grid(a, w, h, 0.8f * zoomA / z) ?: return null
        val gb = grid(b, w, h, 0.8f * zoomB / z) ?: return null
        // Same scene? Correlation of brightness over a 6 x 6 grid.
        fun luma(g: FloatArray, i: Int) = 0.2126f * g[i * 3] + 0.7152f * g[i * 3 + 1] + 0.0722f * g[i * 3 + 2]
        var ma = 0f; var mb = 0f
        for (i in 0 until CELLS) { ma += luma(ga, i); mb += luma(gb, i) }
        ma /= CELLS; mb /= CELLS
        var ab = 0f; var aa = 0f; var bb = 0f
        for (i in 0 until CELLS) { val x = luma(ga, i) - ma; val y = luma(gb, i) - mb; ab += x * y; aa += x * x; bb += y * y }
        if (aa < 1e-4f || bb < 1e-4f || ab / sqrt(aa * bb) < 0.85f || ma < 0.01f || mb < 0.01f) return null
        // Ratios to green per cell, and their medians: one coloured object cannot decide.
        fun med(c: Int): Float? {
            val r = (0 until CELLS).filter { luma(ga, it) in 0.01f..0.8f && luma(gb, it) in 0.01f..0.8f }
                .map { (ga[it * 3 + c] / ga[it * 3 + 1]) / (gb[it * 3 + c] / gb[it * 3 + 1]) }.filter { it.isFinite() }.sorted()
            return if (r.size < CELLS / 3) null else r[r.size / 2]
        }
        val r = med(0) ?: return null; val bl = med(2) ?: return null
        // Far apart is not two lenses disagreeing, it is different light.
        if (r !in 0.75f..1.33f || bl !in 0.75f..1.33f) return null
        return normal(floatArrayOf(r, 1f, bl))
    }

    private const val CELLS = 36

    /** Linear mean colour of a 6 x 6 grid over the centre [f] of the picture. */
    private fun grid(p: IntArray, w: Int, h: Int, f: Float): FloatArray? {
        val cw = w * f; val ch = h * f; if (cw < 12 || ch < 12) return null
        val x0 = (w - cw) / 2; val y0 = (h - ch) / 2; val o = FloatArray(CELLS * 3)
        for (gy in 0 until 6) for (gx in 0 until 6) {
            val xa = (x0 + gx * cw / 6).toInt(); val xb = (x0 + (gx + 1) * cw / 6).toInt().coerceAtMost(w); val ya = (y0 + gy * ch / 6).toInt(); val yb = (y0 + (gy + 1) * ch / 6).toInt().coerceAtMost(h)
            var r = 0f; var g = 0f; var b = 0f; var n = 0
            for (y in ya until yb) for (x in xa until xb) { val c = p[y * w + x]; r += L[(c shr 16) and 0xFF]; g += L[(c shr 8) and 0xFF]; b += L[c and 0xFF]; n++ }
            val i = (gy * 6 + gx) * 3; val k = 1f / n.coerceAtLeast(1)
            o[i] = r * k + 1e-4f; o[i + 1] = g * k + 1e-4f; o[i + 2] = b * k + 1e-4f
        }
        return o
    }

    private val L = FloatArray(256) { (it / 255f).pow(2.2f) }

    /** Keeps brightness, and keeps the correction small. */
    fun normal(g: FloatArray): FloatArray {
        val y = 0.2126f * g[0] + 0.7152f * g[1] + 0.0722f * g[2]
        return FloatArray(3) { (g[it] / y).coerceIn(1f - LIMIT, 1f + LIMIT) }
    }
}
