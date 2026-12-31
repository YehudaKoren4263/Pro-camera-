package app.obscura.camera.time

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Geometry on whole frames: rotation, resizing, and the zoom-burst effect. */
object FrameOps {

    /** Rotates a frame clockwise by 0/90/180/270 degrees (so frames from any lens become upright). */
    fun rotate(f: YuvFrame, degrees: Int): YuvFrame {
        val r = ((degrees % 360) + 360) % 360
        if (r == 0) return f
        val ow = if (r == 180) f.w else f.h; val oh = if (r == 180) f.h else f.w
        fun plane(src: ByteArray, w: Int, h: Int): ByteArray {
            val pw = if (r == 180) w else h; val ph = if (r == 180) h else w
            val out = ByteArray(pw * ph)
            for (y in 0 until ph) for (x in 0 until pw) {
                // Output (x, y) reads the source pixel that rotates onto it.
                val sx: Int; val sy: Int
                when (r) {
                    90 -> { sx = y; sy = h - 1 - x }
                    180 -> { sx = w - 1 - x; sy = h - 1 - y }
                    else -> { sx = w - 1 - y; sy = x }
                }
                out[y * pw + x] = src[sy * w + sx]
            }
            return out
        }
        return YuvFrame(ow, oh, plane(f.y, f.w, f.h), plane(f.u, f.cw, f.ch), plane(f.v, f.cw, f.ch)).also { it.timestampNs = f.timestampNs }
    }

    /**
     * Resizes [f] to exactly [w] x [h], filling the frame (centre crop when aspect ratios differ),
     * bilinear. Lets a double exposure combine frames from different lenses.
     */
    fun resizeCover(f: YuvFrame, w: Int, h: Int): YuvFrame {
        if (f.w == w && f.h == h) return f
        val s = max(w.toFloat() / f.w, h.toFloat() / f.h)
        val ox = (f.w - w / s) / 2f; val oy = (f.h - h / s) / 2f
        fun plane(src: ByteArray, sw: Int, sh: Int, dw: Int, dh: Int, k: Int): ByteArray {
            val out = ByteArray(dw * dh)
            for (y in 0 until dh) {
                val fy = ((y + 0.5f) * k / s + oy - 0.5f * k) / k
                val y0 = fy.toInt().coerceIn(0, sh - 1); val y1 = min(sh - 1, y0 + 1); val ay = (fy - y0).coerceIn(0f, 1f)
                for (x in 0 until dw) {
                    val fx = ((x + 0.5f) * k / s + ox - 0.5f * k) / k
                    val x0 = fx.toInt().coerceIn(0, sw - 1); val x1 = min(sw - 1, x0 + 1); val ax = (fx - x0).coerceIn(0f, 1f)
                    fun p(xx: Int, yy: Int) = (src[yy * sw + xx].toInt() and 0xFF).toFloat()
                    val v = (p(x0, y0) * (1 - ax) + p(x1, y0) * ax) * (1 - ay) + (p(x0, y1) * (1 - ax) + p(x1, y1) * ax) * ay
                    out[y * dw + x] = (v + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
            return out
        }
        return YuvFrame(w, h, plane(f.y, f.w, f.h, w, h, 1), plane(f.u, f.cw, f.ch, w / 2, h / 2, 2), plane(f.v, f.cw, f.ch, w / 2, h / 2, 2))
    }

    /**
     * Zoom burst ("zoom blur"): what turning the zoom ring during the exposure does. Each pixel
     * becomes the average along the line towards the centre, longer the further out it is, so
     * streaks radiate from the subject; a soft disc around the centre stays sharp.
     *
     * @param cx, cy centre in 0..1 of the frame (the tapped subject)
     * @param strength fraction of the distance smeared (0.08 gentle .. 0.3 wild)
     * @param sharp radius of the sharp centre, as a fraction of the frame diagonal
     */
    fun zoomBurst(f: YuvFrame, cx: Float, cy: Float, strength: Float, sharp: Float = 0.12f): YuvFrame {
        val y = blurPlane(f.y, f.w, f.h, cx, cy, strength, sharp)
        val u = blurPlane(f.u, f.cw, f.ch, cx, cy, strength, sharp)
        val v = blurPlane(f.v, f.cw, f.ch, cx, cy, strength, sharp)
        return YuvFrame(f.w, f.h, y, u, v).also { it.timestampNs = f.timestampNs }
    }

    private fun blurPlane(src: ByteArray, w: Int, h: Int, cxn: Float, cyn: Float, strength: Float, sharp: Float): ByteArray {
        val out = ByteArray(w * h)
        val cx = cxn * w; val cy = cyn * h
        val diag = sqrt(w.toFloat() * w + h.toFloat() * h)
        val r0 = sharp * diag; val r1 = r0 * 2.2f
        java.util.stream.IntStream.range(0, h).parallel().forEach { yy ->
            for (xx in 0 until w) {
                val dx = xx - cx; val dy = yy - cy
                val d = sqrt(dx * dx + dy * dy)
                // Smooth ramp from sharp centre to full streaks.
                val t = ((d - r0) / (r1 - r0)).coerceIn(0f, 1f)
                val amt = strength * t * t * (3 - 2 * t)
                val len = d * amt
                if (len < 0.75f) { out[yy * w + xx] = src[yy * w + xx]; continue }
                val n = (len / 1.2f).toInt().coerceIn(2, 64)
                var acc = 0f
                for (i in 0 until n) {
                    val k = 1f - amt * i / (n - 1)
                    val sx = cx + dx * k; val sy = cy + dy * k
                    val x0 = sx.toInt().coerceIn(0, w - 1); val y0 = sy.toInt().coerceIn(0, h - 1)
                    val x1 = min(w - 1, x0 + 1); val y1 = min(h - 1, y0 + 1)
                    val ax = (sx - x0).coerceIn(0f, 1f); val ay = (sy - y0).coerceIn(0f, 1f)
                    fun p(a: Int, b: Int) = (src[b * w + a].toInt() and 0xFF).toFloat()
                    acc += (p(x0, y0) * (1 - ax) + p(x1, y0) * ax) * (1 - ay) + (p(x0, y1) * (1 - ax) + p(x1, y1) * ax) * ay
                }
                out[yy * w + xx] = (acc / n + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    /**
     * Natural local tone mapping ("HDR" the way phone pipelines do it, but restrained): the
     * scene's large-scale light is measured on a coarse grid in log luminance, smoothed, then
     * brought back per pixel with an edge-aware (joint bilateral) upsample so the change follows
     * real edges instead of haloing across them. Dark regions are lifted, bright ones held back;
     * every pixel keeps its own detail because only the slowly varying light is changed.
     * Colour keeps its saturation (chroma scaled with the lift). [strength] 0 = off, 1 = strong.
     */
    fun localTone(f: YuvFrame, strength: Float): YuvFrame {
        if (strength <= 0f) return f
        val w = f.w; val h = f.h
        val cell = max(8, w / 128)
        val gw = (w + cell - 1) / cell; val gh = (h + cell - 1) / cell
        val lin = FloatArray(256) { Math.pow((it / 255.0).coerceAtLeast(1.0 / 512), 2.2).toFloat() }
        val log2 = FloatArray(256) { (kotlin.math.ln(lin[it].toDouble() + 1e-4) / kotlin.math.ln(2.0)).toFloat() }
        // 1. Mean log luminance per cell.
        val mean = FloatArray(gw * gh)
        java.util.stream.IntStream.range(0, gh).parallel().forEach { gy ->
            for (gx in 0 until gw) {
                var s = 0f; var n = 0
                val y1 = min(h, (gy + 1) * cell); val x1 = min(w, (gx + 1) * cell)
                var y = gy * cell
                while (y < y1) { var x = gx * cell; while (x < x1) { s += log2[f.y[y * w + x].toInt() and 0xFF]; n++; x += 2 }; y += 2 }
                mean[gy * gw + gx] = if (n == 0) -2.5f else s / n
            }
        }
        // Only scenes that really have a wide range get lifted: a window and a dark room, sun and
        // shade. An ordinary scene (range under ~4 stops between its dark and bright parts) is
        // left as exposed, so photos are not brightened for nothing.
        val sortedCells = mean.copyOf().apply { sort() }
        val range = sortedCells[(sortedCells.size * 0.95f).toInt().coerceAtMost(sortedCells.size - 1)] - sortedCells[(sortedCells.size * 0.05f).toInt()]
        val strength = strength * ((range - 4f) / 2f).coerceIn(0f, 1f)
        if (strength <= 0.01f) return f
        // 2. The large-scale light: a smooth version of the grid.
        // Edge-aware: a cell only averages with cells of similar light, so a bright window
        // never leaks into the dark wall beside it (which would leave a dark ring there).
        val base = bilateralGrid(bilateralGrid(mean, gw, gh, 3, 0.8f), gw, gh, 3, 0.8f)
        val mid = -2.47f   // log2(0.18), middle grey
        val hi = -0.86f    // log2(0.55)
        // Calibrated so that "natural" (0.5) opens a very dark region by up to ~2.2 stops, as
        // phone pipelines do for an interior against a window; "strong" (0.85) by up to 3.
        fun gainEv(b: Float): Float {
            val lift = if (b < mid) min(3f, 2f * strength * min(2.2f, 0.5f * (mid - b))) else 0f
            val hold = if (b > hi) strength * min(1.0f, 0.5f * (b - hi)) else 0f
            return lift - hold
        }
        val y2 = ByteArray(w * h); val u2 = f.u.copyOf(); val v2 = f.v.copyOf()
        val cw = f.cw
        // Tables instead of exp/pow per pixel (error well under half a level).
        val rangeW = FloatArray(1025) { i -> val d = i / 64f; kotlin.math.exp(-(d * d) / (2f * 0.6f * 0.6f)) } // |d| in 0..16 EV
        val pow2 = FloatArray(1537) { i -> Math.pow(2.0, (i - 768) / 256.0).toFloat() } // 2^x, x in -3..3
        val gamma = FloatArray(4097) { i -> (Math.pow(i / 4096.0, 1 / 2.2) * 255.0).toFloat() }
        fun rw(d: Float): Float { val k = (kotlin.math.abs(d) * 64f).toInt(); return if (k >= 1025) 0f else rangeW[k] }
        java.util.stream.IntStream.range(0, h).parallel().forEach { y ->
            val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, gh - 1f)
            val gy0 = fy.toInt(); val gy1 = min(gh - 1, gy0 + 1); val ay = fy - gy0
            for (x in 0 until w) {
                val yy = f.y[y * w + x].toInt() and 0xFF
                val lp = log2[yy]
                val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, gw - 1f)
                val gx0 = fx.toInt(); val gx1 = min(gw - 1, gx0 + 1); val ax = fx - gx0
                // Joint bilateral: neighbouring cells count less when their light differs from this pixel's.
                val k00 = gy0 * gw + gx0; val k10 = gy0 * gw + gx1; val k01 = gy1 * gw + gx0; val k11 = gy1 * gw + gx1
                val w00 = (1 - ax) * (1 - ay) * rw(lp - mean[k00]) + 1e-6f
                val w10 = ax * (1 - ay) * rw(lp - mean[k10]) + 1e-6f
                val w01 = (1 - ax) * ay * rw(lp - mean[k01]) + 1e-6f
                val w11 = ax * ay * rw(lp - mean[k11]) + 1e-6f
                val b = (w00 * base[k00] + w10 * base[k10] + w01 * base[k01] + w11 * base[k11]) / (w00 + w10 + w01 + w11)
                val g = gainEv(b).coerceIn(-3f, 3f)
                var l = lin[yy] * pow2[((g + 3f) * 256f).toInt().coerceIn(0, 1536)]
                if (l > 0.8f) l = 0.8f + 0.2f * (1f - kotlin.math.exp(-(l - 0.8f) / 0.2f))
                val out = (gamma[(l * 4096f).toInt().coerceIn(0, 4096)] + 0.5f).toInt().coerceIn(0, 255)
                y2[y * w + x] = out.toByte()
                if ((x and 1) == 0 && (y and 1) == 0) {
                    val ratio = ((out + 6f) / (yy + 6f)).let { Math.pow(it.toDouble(), 0.6).toFloat() }.coerceIn(0.7f, 1.6f)
                    val k = (y / 2) * cw + x / 2
                    u2[k] = (128 + ((f.u[k].toInt() and 0xFF) - 128) * ratio).toInt().coerceIn(0, 255).toByte()
                    v2[k] = (128 + ((f.v[k].toInt() and 0xFF) - 128) * ratio).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return YuvFrame(w, h, y2, u2, v2).also { it.timestampNs = f.timestampNs }
    }

    private fun bilateralGrid(a: FloatArray, w: Int, h: Int, r: Int, sigma: Float): FloatArray {
        val o = FloatArray(a.size); val s2 = 2 * sigma * sigma
        for (y in 0 until h) for (x in 0 until w) {
            val c = a[y * w + x]; var s = 0f; var ws = 0f
            for (dy in -r..r) { val yy = y + dy; if (yy !in 0 until h) continue
                for (dx in -r..r) { val xx = x + dx; if (xx !in 0 until w) continue
                    val v = a[yy * w + xx]; val d = v - c
                    val wt = kotlin.math.exp(-(d * d) / s2 - (dx * dx + dy * dy) / (2f * r * r))
                    s += wt * v; ws += wt } }
            o[y * w + x] = s / ws
        }
        return o
    }

    private fun blurGrid(a: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val t = FloatArray(a.size); val o = FloatArray(a.size)
        for (y in 0 until h) for (x in 0 until w) { var s = 0f; var n = 0; for (k in -r..r) { val xx = x + k; if (xx in 0 until w) { s += a[y * w + xx]; n++ } }; t[y * w + x] = s / n }
        for (y in 0 until h) for (x in 0 until w) { var s = 0f; var n = 0; for (k in -r..r) { val yy = y + k; if (yy in 0 until h) { s += t[yy * w + x]; n++ } }; o[y * w + x] = s / n }
        return o
    }
}
