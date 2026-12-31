package app.obscura.camera

import app.obscura.camera.time.Blend
import app.obscura.camera.time.DoubleExposure
import app.obscura.camera.time.FrameOps
import app.obscura.camera.time.YuvFrame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class QualityTest {
    private val w = 512; private val h = 384
    /** A room with a window: dark interior with texture, a bright window with texture. */
    private fun room(): YuvFrame {
        val r = Random(4)
        val y = ByteArray(w * h) { i -> val x = i % w; val n = r.nextInt(12) - 6; (if (x < w / 2) 22 + n else 228 + n).coerceIn(0, 255).toByte() }
        return YuvFrame(w, h, y, ByteArray(w / 2 * (h / 2)) { 120.toByte() }, ByteArray(w / 2 * (h / 2)) { 140.toByte() })
    }
    private fun mean(f: YuvFrame, x0: Int, x1: Int): Double { var s = 0.0; var n = 0; for (y in 40 until h - 40) for (x in x0 until x1) { s += f.y[y * w + x].toInt() and 0xFF; n++ }; return s / n }
    private fun sd(f: YuvFrame, x0: Int, x1: Int): Double { val m = mean(f, x0, x1); var s = 0.0; var n = 0; for (y in 40 until h - 40) for (x in x0 until x1) { val d = (f.y[y * w + x].toInt() and 0xFF) - m; s += d * d; n++ }; return Math.sqrt(s / n) }

    @Test fun localToneLiftsShadowsHoldsHighlightsWithoutHalo() {
        val f = room(); val o = FrameOps.localTone(f, 0.6f)
        val darkBefore = mean(f, 20, 200); val darkAfter = mean(o, 20, 200)
        val brightAfter = mean(o, 300, 490)
        // Halo: dark pixels right at the window edge vs far inside the room.
        val nearEdge = mean(o, w / 2 - 6, w / 2 - 2); val farInside = mean(o, 30, 60)
        println("local tone: shadows %.0f -> %.0f, window %.0f -> %.0f, texture %.1f -> %.1f, halo %.1f".format(
            darkBefore, darkAfter, mean(f, 300, 490), brightAfter, sd(f, 20, 200), sd(o, 20, 200), nearEdge - farInside))
        assertTrue(darkAfter > darkBefore + 20)       // shadows open up
        assertTrue(brightAfter < 250)                 // the window does not clip
        assertTrue(sd(o, 20, 200) > sd(f, 20, 200))   // detail in the shadows grows with them
        assertTrue(abs(nearEdge - farInside) < 10)    // no glow along the edge
    }

    @Test fun localToneLeavesAWellExposedSceneAlmostAlone() {
        val r = Random(2)
        val f = YuvFrame(w, h, ByteArray(w * h) { (118 + r.nextInt(16)).toByte() }, ByteArray(w / 2 * (h / 2)) { 128.toByte() }, ByteArray(w / 2 * (h / 2)) { 128.toByte() })
        val o = FrameOps.localTone(f, 0.6f)
        println("local tone mid-grey: %.1f -> %.1f".format(mean(f, 0, w), mean(o, 0, w)))
        assertTrue(abs(mean(o, 0, w) - mean(f, 0, w)) < 3)
    }

    @Test fun silhouetteDoubleExposureFillsTheSubject() {
        val subject = 0xFF202020.toInt(); val sky = 0xFFE8E8E8.toInt(); val forest = 0xFF2E6B3A.toInt()
        // Inside the dark subject: the second frame (forest) shows as it is.
        val inside = DoubleExposure.blendPixel(subject, forest, Blend.SILHOUETTE)
        // In the bright background: stays bright.
        val outside = DoubleExposure.blendPixel(sky, forest, Blend.SILHOUETTE)
        assertTrue(inside == forest)
        assertTrue(((outside shr 8) and 0xFF) > 220)
    }

    @Test fun localToneSpeedAtPhoneSize() {
        val fw = 4080; val fh = 3072; val r = Random(1)
        val f = YuvFrame(fw, fh, ByteArray(fw * fh) { (r.nextInt(220) + 10).toByte() }, ByteArray(fw / 2 * (fh / 2)) { 128.toByte() }, ByteArray(fw / 2 * (fh / 2)) { 128.toByte() })
        FrameOps.localTone(f, 0.5f)
        val t = System.nanoTime(); FrameOps.localTone(f, 0.5f)
        println("local tone 12.6MP: %d ms".format((System.nanoTime() - t) / 1_000_000))
    }

    @Test fun lookStrengthBlendsExactlyBetweenOriginalAndLook() {
        val look = app.obscura.camera.camera.Looks.ALL.first { it.id == "leica_classic" }
        val half = look.withStrength(0.5f)
        assertTrue(look.withStrength(1f) === look)
        var worst = 0
        val r = Random(8)
        repeat(2000) {
            val p = (0xFF shl 24) or (r.nextInt(256) shl 16) or (r.nextInt(256) shl 8) or r.nextInt(256)
            val full = look.lut.apply(p); val mid = half.lut.apply(p)
            for (sh in intArrayOf(16, 8, 0)) {
                val expect = (((p shr sh) and 0xFF) + ((full shr sh) and 0xFF)) / 2f
                worst = maxOf(worst, abs(((mid shr sh) and 0xFF) - expect).toInt())
            }
        }
        println("look strength 50%%: worst difference from the exact midpoint %d level(s)".format(worst))
        assertTrue(worst <= 1)
    }

    @Test fun newCameraLooksAreDistinct() {
        val ids = listOf("rich", "leica_classic", "leica_contemporary", "leica_eternal", "leica_mono", "hasselblad_natural",
            "gr_positive", "gr_negative", "gr_hicon", "sony_fl", "nikon_rich", "contax_t2", "cinestill800t")
        val looks = ids.map { id -> app.obscura.camera.camera.Looks.ALL.first { it.id == id } }
        val probes = intArrayOf(0xFFDBA384.toInt(), 0xFF6A93D9.toInt(), 0xFF548033.toInt(), 0xFFC72824.toInt(), 0xFF808080.toInt(), 0xFF303030.toInt())
        for (i in looks.indices) for (j in i + 1 until looks.size) {
            var d = 0.0
            for (p in probes) { val a = looks[i].lut.apply(p); val b = looks[j].lut.apply(p); for (sh in intArrayOf(16, 8, 0)) d += abs(((a shr sh) and 0xFF) - ((b shr sh) and 0xFF)) }
            assertTrue("${looks[i].id} vs ${looks[j].id} too similar (${d / 18})", d / 18 > 3)
        }
    }

    @Test fun ordinaryScenesAreNotBrightened() {
        // A normal scene: shadows and lights within ~3 stops. Local tone must leave it alone.
        val r = Random(6)
        val f = YuvFrame(w, h, ByteArray(w * h) { i -> val x = i % w; ((if (x < w / 2) 70 else 150) + r.nextInt(16) - 8).toByte() },
            ByteArray(w / 2 * (h / 2)) { 128.toByte() }, ByteArray(w / 2 * (h / 2)) { 128.toByte() })
        val o = FrameOps.localTone(f, 0.85f)
        println("local tone ordinary scene: %.1f -> %.1f (dark half)".format(mean(f, 20, 200), mean(o, 20, 200)))
        assertTrue(abs(mean(o, 20, 200) - mean(f, 20, 200)) < 2)
    }
}
