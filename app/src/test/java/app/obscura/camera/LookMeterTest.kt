package app.obscura.camera

import app.obscura.camera.camera.*
import app.obscura.camera.time.YuvFrame
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

class LookMeterTest {
    private val w = 96; private val h = 128
    private fun grey(v: Int) = (0xFF shl 24) or (v.coerceIn(0, 255) * 0x010101)
    private fun img(f: (Int, Int) -> Int) = IntArray(w * h) { f(it % w, it / w) }
    private fun preset(a: String) = PresetImport.read("p.xmp", "<x:xmpmeta><rdf:Description crs:PresetType=\"Normal\" $a/></x:xmpmeta>".toByteArray()).presets.single().let { Look("utest", "t", "", LookCategory.USER, LookSpec(), null, it.lut) }
    private fun expose(px: IntArray, ev: Float) = IntArray(px.size) { i -> val k = { s: Int -> (255 * (((px[i] shr s and 255) / 255f).pow(2.2f) * 2f.pow(ev)).coerceAtMost(1f).pow(1 / 2.2f)).toInt() }; (0xFF shl 24) or (k(16) shl 16) or (k(8) shl 8) or k(0) }
    private val bright = preset("crs:Exposure2012=\"+1.2\" crs:Whites2012=\"+40\"")
    private val mild = preset("crs:Contrast2012=\"+15\" crs:Saturation=\"-10\"")
    private val normal = img { x, y -> grey((40 + 150 * y / h + 25 * sin(x / 6.0)).toInt()) }
    private val sky = img { x, y -> grey(if (y < 80) 205 + x / 4 else 60) }

    @Test fun neutralAndMildLooksLeaveTheMeterAlone() {
        assertEquals(0f, LookMeter.suggest(normal, w, h, Looks.NEUTRAL, 0f), 0f)
        assertEquals(0f, LookMeter.suggest(normal, w, h, mild, 0f), 0.34f)
    }

    @Test fun aBrightPresetOnABrightSkyGetsLessLight() {
        val ev = LookMeter.suggest(sky, w, h, bright, 0f); assertTrue("$ev", ev <= -0.66f)
        fun burnt(px: IntArray) = px.count { (bright.lut.apply(it) and 255) > 246 } / px.size.toFloat()
        println("LOOKMETER sky: ev=$ev burnt ${burnt(sky)} -> ${burnt(expose(sky, ev))}")
        assertTrue(burnt(expose(sky, ev)) < burnt(sky) * 0.35f)
    }

    /** With the correction in place the reading must ask for the same correction, not for more. */
    @Test fun theLoopIsStable() {
        var ev = 0f
        repeat(6) { ev = LookMeter.suggest(expose(sky, ev), w, h, bright, ev) }
        val again = LookMeter.suggest(expose(sky, ev), w, h, bright, ev)
        assertEquals(ev, again, 0.34f)
        val s = LookMeter.Smoother(); assertEquals(0f, s.next(-1f), 0f); assertEquals(-1f, s.next(-1f), 0f); assertEquals(-1f, s.next(-0.9f), 0f); assertEquals(-1f, s.next(0.3f), 0f)
    }

    @Test fun nightStaysNight() {
        val night = img { x, y -> grey(if ((x / 9 + y / 11) % 9 == 0) 230 else 18 + y / 12) }
        assertTrue(LookMeter.suggest(night, w, h, mild, 0f) in -0.67f..0.34f)
    }

    @Test fun lensesAgreeAfterMatching() {
        // One scene, two lenses; the second is twice as long and sees everything bluer.
        fun scene(x: Float, y: Float): Triple<Float, Float, Float> { val a = 0.5f + 0.3f * sin(x * 7f) * sin(y * 5f); return Triple(a * 0.9f, a * 0.8f, a * (0.5f + 0.3f * sin(x * 3f))) }
        fun shot(z: Float, r: Float, b: Float) = img { x, y -> val (p, q, s) = scene((x - 48) / 48f / z, (y - 64) / 48f / z); val e = { v: Float -> (255 * v.coerceIn(0f, 1f).pow(1 / 2.2f)).toInt() }; (0xFF shl 24) or (e(p * r) shl 16) or (e(q) shl 8) or e(s * b) }
        val g = LensMatch.gains(shot(1f, 1f, 1f), 1f, shot(2.1f, 0.94f, 1.05f), 2.1f, w, h)!!
        assertEquals(1f / 0.94f, g[0] / g[1], 0.02f); assertEquals(1f / 1.05f, g[2] / g[1], 0.02f)
        assertNull("another scene", LensMatch.gains(shot(1f, 1f, 1f), 1f, img { x, y -> grey((x * 31 + y * 17) % 200 + 20) }, 2f, w, h))
    }

    // ---- Processing dial ---------------------------------------------------------------------

    private fun frame(w: Int, h: Int, noise: Float, f: (Float, Float) -> Float): YuvFrame {
        val r = java.util.Random(3)
        return YuvFrame(w, h, ByteArray(w * h) { (f((it % w).toFloat(), (it / w).toFloat()) + r.nextGaussian().toFloat() * noise).toInt().coerceIn(0, 255).toByte() },
            ByteArray(w * h / 4) { (120 + r.nextGaussian().toFloat() * noise).toInt().toByte() }, ByteArray(w * h / 4) { (136 + r.nextGaussian().toFloat() * noise).toInt().toByte() })
    }
    private fun tex(x: Float, y: Float) = 120f + 45f * sin(x * 0.09f + 2f * sin(y * 0.021f)) * sin(y * 0.071f) + 30f * sin(x * 0.033f + y * 0.027f) + 20f * sin(x * 0.27f + y * 0.11f)
    private fun rms(a: YuvFrame, b: YuvFrame, m: Int = 40): Float { var s = 0.0; var n = 0; for (y in m until a.h - m) for (x in m until a.w - m) { val d = (a.y[y * a.w + x].toInt() and 255) - (b.y[y * a.w + x].toInt() and 255); s += d * d; n++ }; return Math.sqrt(s / n).toFloat() }

    @Test fun theRawIsLaidOverTheJpeg() {
        val w = 1280; val h = 960
        val vendor = frame(w, h, 0f, ::tex)
        // RAW: slightly larger field, shifted, and with barrel distortion the maker's JPEG corrected.
        val raw = frame(w, h, 0f) { x, y -> val u = (x - 640) / 640; val v = (y - 480) / 640; val k = 1.012f * (1 + 0.008f * (u * u + v * v)); tex(640 + (x - 640) * k + 5f, 480 + (y - 480) * k - 4f) }
        val before = rms(vendor, raw); val n = ProcessingDial.register(vendor, raw); val after = rms(vendor, n.frame)
        println("DIAL registration rms $before -> $after, registered ${n.registered}")
        assertTrue("$before -> $after", after < before * 0.16f); assertTrue(n.registered > 0.9f)
    }

    @Test fun whatMovedIsNotDoubled() {
        val w = 1280; val h = 960
        val vendor = frame(w, h, 0f, ::tex); val raw = frame(w, h, 0f) { x, y -> if (x in 400f..720f && y in 300f..660f) tex(x + 300f, y + 217f) else tex(x, y) }
        val n = ProcessingDial.register(vendor, raw); val r = IntArray(2)
        for (y in 400 until 560) for (x in 480 until 640) { val v = vendor.y[y * w + x].toInt() and 255; r[0] += abs(v - (raw.y[y * w + x].toInt() and 255)); r[1] += abs(v - (n.frame.y[y * w + x].toInt() and 255)) }
        assertTrue("${r[0]} -> ${r[1]}", r[1] < r[0] * 0.55f)
    }

    @Test fun noiseGoesEdgesStay() {
        val clean = frame(640, 480, 0f) { x, _ -> if (x < 320) 80f else 170f }; val noisy = frame(640, 480, 7f) { x, _ -> if (x < 320) 80f else 170f }
        val m = ProcessingDial.noise(noisy.y, 640, 480); assertEquals(7f, m, 1.5f)
        val d = ProcessingDial.denoise(noisy); println("DIAL noise $m, rms ${rms(clean, noisy)} -> ${rms(clean, d)}")
        assertTrue(rms(clean, d) < rms(clean, noisy) * 0.62f)
        fun at(f: YuvFrame, x: Int) = (100 until 380).map { f.y[it * 640 + x].toInt() and 255 }.average()
        assertTrue(at(d, 322) - at(d, 317) > 82)
        assertSame(clean.y, ProcessingDial.denoise(clean).y)
    }

    @Test fun theEndsOfTheDialAreTheTwoPictures() {
        val a = intArrayOf(0xFF102030.toInt(), 0xFFFFFFFF.toInt()); val b = intArrayOf(0xFFF0E0D0.toInt(), 0xFF000000.toInt()); val o = IntArray(2)
        ProcessingDial.mix(a, b, 0f, o); assertArrayEquals(a, o); ProcessingDial.mix(a, b, 1f, o); assertArrayEquals(b, o)
        ProcessingDial.mix(a, b, 0.5f, o); assertEquals(0xFF808080.toInt(), o[0]); assertEquals(0xFF808080.toInt(), o[1])
    }

    @Test fun dialSpeedAtFullSize() {
        val f = frame(4096, 3072, 4f, ::tex); val t = System.nanoTime(); ProcessingDial.natural(f, f)
        println("DIAL 12.6MP in ${(System.nanoTime() - t) / 1_000_000} ms on ${Runtime.getRuntime().availableProcessors()} cores")
    }
}
