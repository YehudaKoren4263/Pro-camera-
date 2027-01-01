package app.obscura.camera.camera

import app.obscura.camera.depth.FocusStack
import app.obscura.camera.depth.Plane
import app.obscura.camera.depth.Warp
import app.obscura.camera.time.FrameOps
import app.obscura.camera.time.YuvFrame
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The processing dial. One press of the shutter gives two pictures of the same instant: the
 * maker's processed JPEG and the sensor's RAW. Here the RAW becomes a second finished picture,
 * developed by us with no sharpening and no local HDR, laid exactly over the maker's one. With
 * both registered pixel to pixel, "how processed" is no longer a choice before the shot but a
 * slider after it: every position is a plain mix of the two.
 */
object ProcessingDial {
    class Natural(val frame: YuvFrame, /** Share of the picture that registered, 0..1. */ val registered: Float)

    /** The RAW development [raw] (upright) as the natural twin of the maker's picture [vendor] (upright). */
    fun natural(vendor: YuvFrame, raw: YuvFrame): Natural {
        var n = if (raw.w == vendor.w && raw.h == vendor.h) raw else FrameOps.resizeCover(raw, vendor.w, vendor.h)
        n = denoise(n)
        // Same overall brightness as the maker's picture: the dial changes rendering, not exposure.
        n = ToneMatch.apply(n, ToneMatch.exposureCurve(ToneMatch.histogram(n), ToneMatch.histogram(vendor), 0f))
        return register(vendor, n)
    }

    /** [out] = [a] at 0, [b] at 1. */
    fun mix(a: IntArray, b: IntArray, t: Float, out: IntArray, n: Int = a.size) {
        val k = (t.coerceIn(0f, 1f) * 256 + 0.5f).toInt()
        for (i in 0 until n) {
            val p = a[i]; val q = b[i]
            val rb = ((p and 0xFF00FF) * (256 - k) + (q and 0xFF00FF) * k + 0x800080) ushr 8 and 0xFF00FF
            val g = ((p and 0xFF00) * (256 - k) + (q and 0xFF00) * k + 0x8000) ushr 8 and 0xFF00
            out[i] = (0xFF shl 24) or rb or g
        }
    }

    // ---- Registration --------------------------------------------------------------------------

    private const val K = 4
    private const val GX = 16
    private const val GY = 16
    private const val R = 4

    /**
     * Moves [cur] onto [ref]: one global scale and shift, then a grid of local shifts for what the
     * maker's lens correction bent. Where a textured region still does not match (something moved,
     * or the correction is too strong), only the light and colour come from [cur] and the detail
     * from [ref], so the mix can never show a double contour.
     */
    fun register(ref: YuvFrame, cur: YuvFrame): Natural {
        val w = ref.w; val h = ref.h
        val a = edges(Plane.luma(ref, K)); val b = edges(Plane.luma(cur, K))
        val a8 = edges(Plane.luma(ref, K * 2)); val b8 = edges(Plane.luma(cur, K * 2))
        val global = FocusStack.alignFast(a8, b8).scaled(2f)
        val cx = (a.w - 1) / 2f; val cy = (a.h - 1) / 2f
        val dx = FloatArray(GX * GY); val dy = FloatArray(GX * GY); val conf = FloatArray(GX * GY)
        val bw = a.w / GX; val bh = a.h / GY
        IntStream.range(0, GX * GY).parallel().forEach { i ->
            val x0 = (i % GX) * bw; val y0 = (i / GX) * bh
            val sc = FloatArray((2 * R + 1) * (2 * R + 1)); var ea = 0f
            var best = -2f; var bi = 0
            for (oy in -R..R) for (ox in -R..R) {
                var ab = 0f; var aa = 0f; var bb = 0f; var m = 0
                var y = y0; while (y < y0 + bh) {
                    var x = x0; while (x < x0 + bw) {
                        val p = a.v[y * a.w + x]; val q = b.bilinear(global.x(x.toFloat(), cx) + ox, global.y(y.toFloat(), cy) + oy)
                        ab += p * q; aa += p * p; bb += q * q; m++; x += 2
                    }
                    y += 2
                }
                ea = aa / max(1, m)
                val s = ab / sqrt(aa * bb + 1e-9f); val j = (oy + R) * (2 * R + 1) + ox + R
                sc[j] = s; if (s > best) { best = s; bi = j }
            }
            if (ea < 2.5e-5f) { conf[i] = 1f; return@forEach } // flat: nothing to double
            val ox = bi % (2 * R + 1) - R; val oy = bi / (2 * R + 1) - R
            fun peak(l: Float, c: Float, r: Float): Float { val d = l - 2 * c + r; return if (d >= -1e-6f) 0f else (0.5f * (l - r) / d).coerceIn(-0.5f, 0.5f) }
            val sx = if (abs(ox) < R) peak(sc[bi - 1], sc[bi], sc[bi + 1]) else 0f
            val sy = if (abs(oy) < R) peak(sc[bi - 2 * R - 1], sc[bi], sc[bi + 2 * R + 1]) else 0f
            if (best > 0.35f) { dx[i] = ox + sx; dy[i] = oy + sy }
            conf[i] = ((best - 0.6f) / 0.2f).coerceIn(0f, 1f)
        }
        fun grid(g: FloatArray, x: Float, y: Float): Float {
            val fx = (x / (bw * K) - 0.5f).coerceIn(0f, GX - 1f); val fy = (y / (bh * K) - 0.5f).coerceIn(0f, GY - 1f)
            val i = fx.toInt().coerceAtMost(GX - 2); val j = fy.toInt().coerceAtMost(GY - 2); val p = fx - i; val q = fy - j
            return (g[j * GX + i] * (1 - p) + g[j * GX + i + 1] * p) * (1 - q) + (g[(j + 1) * GX + i] * (1 - p) + g[(j + 1) * GX + i + 1] * p) * q
        }
        val full = global.scaled(K.toFloat()); val fcx = (w - 1) / 2f; val fcy = (h - 1) / 2f
        val lowA = Plane.boxBlur(Plane.luma(ref, 8), 7); val lowB = Plane.boxBlur(Plane.luma(cur, 8), 7)
        val oy = ByteArray(w * h); val ou = ByteArray(ref.u.size); val ov = ByteArray(ref.v.size); val cw = w / 2
        IntStream.range(0, h).parallel().forEach { y ->
            for (x in 0 until w) {
                val fx = x.toFloat(); val fy = y.toFloat()
                val sx = full.x(fx, fcx) + grid(dx, fx, fy) * K; val sy = full.y(fy, fcy) + grid(dy, fx, fy) * K
                var v = bil(cur.y, w, h, sx, sy)
                val c = grid(conf, fx, fy)
                if (c < 0.995f) {
                    val la = lowA.bilinear((fx + 0.5f) / 8 - 0.5f, (fy + 0.5f) / 8 - 0.5f) * 255f; val lb = lowB.bilinear((sx + 0.5f) / 8 - 0.5f, (sy + 0.5f) / 8 - 0.5f) * 255f
                    v = v * c + ((ref.y[y * w + x].toInt() and 0xFF) - la + lb) * (1 - c)
                }
                oy[y * w + x] = (v + 0.5f).toInt().coerceIn(0, 255).toByte()
                if (x and 1 == 0 && y and 1 == 0) {
                    val k = (y / 2) * cw + x / 2
                    ou[k] = (bil(cur.u, cw, h / 2, sx / 2, sy / 2) + 0.5f).toInt().coerceIn(0, 255).toByte()
                    ov[k] = (bil(cur.v, cw, h / 2, sx / 2, sy / 2) + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return Natural(YuvFrame(w, h, oy, ou, ov), conf.average().toFloat())
    }

    /** What both renderings share whatever their tone: structure, with the slow light removed. */
    private fun edges(p: Plane): Plane {
        val s = Plane.boxBlur(p, 1); val l = Plane.boxBlur(p, 6)
        return Plane(p.w, p.h, FloatArray(p.v.size) { s.v[it] - l.v[it] })
    }

    private fun bil(a: ByteArray, w: Int, h: Int, x: Float, y: Float): Float {
        val xc = x.coerceIn(0f, w - 1f); val yc = y.coerceIn(0f, h - 1f)
        val x0 = xc.toInt(); val y0 = yc.toInt(); val x1 = min(w - 1, x0 + 1); val y1 = min(h - 1, y0 + 1); val p = xc - x0; val q = yc - y0
        fun v(i: Int) = (a[i].toInt() and 0xFF).toFloat()
        return (v(y0 * w + x0) * (1 - p) + v(y0 * w + x1) * p) * (1 - q) + (v(y1 * w + x0) * (1 - p) + v(y1 * w + x1) * p) * q
    }

    // ---- Noise ---------------------------------------------------------------------------------

    /** Noise level of a plane in 8-bit steps, measured on its flattest blocks. */
    fun noise(p: ByteArray, w: Int, h: Int): Float {
        val s = ArrayList<Float>(); val n = 16
        var y = 1
        while (y + n < h - 1) {
            var x = 1
            while (x + n < w - 1) {
                var d = 0f
                for (yy in y until y + n step 2) for (xx in x until x + n step 2) {
                    val i = yy * w + xx
                    d += abs((p[i].toInt() and 0xFF) - ((p[i - 1].toInt() and 0xFF) + (p[i + 1].toInt() and 0xFF) + (p[i - w].toInt() and 0xFF) + (p[i + w].toInt() and 0xFF)) / 4f)
                }
                s += d / (n * n / 4); x += n * 4
            }
            y += n * 4
        }
        if (s.isEmpty()) return 0f
        s.sort()
        return s[s.size / 5] * 1.2533f / 1.118f
    }

    /**
     * Quiet, not plastic: colour noise goes, because nobody likes coloured speckle; a third of the
     * brightness grain stays, because that is what keeps skin and walls from looking like wax. The
     * strength follows the measured noise, so a clean daylight frame passes through untouched.
     */
    fun denoise(f: YuvFrame): YuvFrame {
        val sy = noise(f.y, f.w, f.h); val sc = max(noise(f.u, f.cw, f.ch), noise(f.v, f.cw, f.ch))
        val y = if (sy < 0.9f) f.y else smooth(f.y, f.w, f.h, 2, min(sy, 14f) * 2.2f, 0.67f)
        val u: ByteArray; val v: ByteArray
        if (sc < 0.6f) { u = f.u; v = f.v } else { val r = min(sc, 14f) * 3f; u = smooth(f.u, f.cw, f.ch, 3, r, 1f); v = smooth(f.v, f.cw, f.ch, 3, r, 1f) }
        return YuvFrame(f.w, f.h, y, u, v).also { it.timestampNs = f.timestampNs }
    }

    /** Bilateral over (2r+1)²; [amount] of the result replaces the original. */
    private fun smooth(p: ByteArray, w: Int, h: Int, r: Int, sigma: Float, amount: Float): ByteArray {
        val rw = FloatArray(256) { exp(-(it * it) / (2f * sigma * sigma)) }
        val out = ByteArray(p.size)
        IntStream.range(0, h).parallel().forEach { y ->
            for (x in 0 until w) {
                val c = p[y * w + x].toInt() and 0xFF; var s = 0f; var n = 0f
                for (yy in max(0, y - r)..min(h - 1, y + r)) { val o = yy * w; for (xx in max(0, x - r)..min(w - 1, x + r)) { val v = p[o + xx].toInt() and 0xFF; val k = rw[abs(v - c)]; s += v * k; n += k } }
                out[y * w + x] = (c + (s / n - c) * amount + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }
}
