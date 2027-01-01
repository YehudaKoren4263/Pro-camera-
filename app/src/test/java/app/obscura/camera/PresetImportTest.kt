package app.obscura.camera

import app.obscura.camera.camera.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

class PresetImportTest {
    private fun xmp(attrs: String, inner: String = "") = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
        <rdf:Description rdf:about="" xmlns:crs="http://ns.adobe.com/camera-raw-settings/1.0/" crs:PresetType="Normal" $attrs>
        <crs:Name><rdf:Alt><rdf:li xml:lang="x-default">Warm &amp; Soft</rdf:li></rdf:Alt></crs:Name>$inner</rdf:Description></rdf:RDF></x:xmpmeta>"""
    private fun one(attrs: String, inner: String = "") = PresetImport.read("a.xmp", xmp(attrs, inner).toByteArray()).presets.single()
    private fun c(l: Lut, r: Int, g: Int, b: Int): Triple<Int, Int, Int> { val p = l.apply((0xFF shl 24) or (r shl 16) or (g shl 8) or b); return Triple((p shr 16) and 255, (p shr 8) and 255, p and 255) }
    private fun cube(n: Int, f: (Float, Float, Float) -> Triple<Float, Float, Float>) = buildString {
        append("TITLE \"Test LUT\"\n# comment\nLUT_3D_SIZE $n\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n")
        for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) { val (x, y, z) = f(r / (n - 1f), g / (n - 1f), b / (n - 1f)); append("$x $y $z\n") }
    }

    @Test fun exposureAndName() {
        val p = one("crs:Exposure2012=\"+1.00\"")
        assertEquals("Warm & Soft", p.name)
        // One stop: display 100 -> about 138 (sRGB), white and black fixed.
        assertEquals(138f, c(p.lut, 100, 100, 100).first.toFloat(), 4f)
        assertEquals(255, c(p.lut, 255, 255, 255).first); assertEquals(0, c(p.lut, 0, 0, 0).first)
    }

    @Test fun pointCurveIsExactAtItsPoints() {
        val p = one("", "<crs:ToneCurvePV2012><rdf:Seq><rdf:li>0, 30</rdf:li><rdf:li>128, 128</rdf:li><rdf:li>255, 230</rdf:li></rdf:Seq></crs:ToneCurvePV2012>")
        assertEquals(30f, c(p.lut, 0, 0, 0).first.toFloat(), 1.5f); assertEquals(128f, c(p.lut, 128, 128, 128).first.toFloat(), 2f); assertEquals(230f, c(p.lut, 255, 255, 255).first.toFloat(), 1.5f)
    }

    @Test fun mixerTouchesOnlyItsColour() {
        val p = one("crs:SaturationAdjustmentBlue=\"-100\"")
        val (r, g, b) = c(p.lut, 60, 90, 190); assertTrue("blue is grey: $r $g $b", maxOf(r, g, b) - minOf(r, g, b) < 30)
        val (r2, g2, b2) = c(p.lut, 200, 120, 60); assertTrue(abs(r2 - 200) < 3 && abs(g2 - 120) < 3 && abs(b2 - 60) < 3)
    }

    @Test fun warmthSplitToneAndCalibration() {
        val w = c(one("crs:IncrementalTemperature=\"+30\"").lut, 128, 128, 128); assertTrue(w.first > w.third + 8)
        val t = c(one("crs:SplitToningShadowHue=\"220\" crs:SplitToningShadowSaturation=\"40\" crs:SplitToningHighlightHue=\"40\" crs:SplitToningHighlightSaturation=\"40\"").lut, 60, 60, 60); assertTrue("$t", t.third > t.first + 5)
        val k = one("crs:BlueSaturation=\"+80\" crs:RedHue=\"+20\"").lut
        assertEquals(Triple(128, 128, 128), c(k, 128, 128, 128)) // calibration never tints grey
        assertTrue(c(k, 80, 110, 180).let { it.third - it.first } > 105)
    }

    @Test fun blackAndWhiteMixAndSpatialParts() {
        val p = one("crs:ConvertToGrayscale=\"True\" crs:GrayMixerBlue=\"-80\" crs:GrainAmount=\"50\" crs:PostCropVignetteAmount=\"-30\" crs:Texture=\"+20\"")
        val (r, g, b) = c(p.lut, 60, 100, 220); assertTrue(r == g && g == b); assertTrue("sky darkened: $r", r < 85)
        assertEquals(0.35f, p.grain, 0.01f); assertEquals(0.3f, p.vignette, 0.01f); assertTrue("Texture" in p.dropped)
    }

    @Test fun profileParametersDoNotLeakIntoThePreset() {
        val p = one("crs:Contrast2012=\"+10\"", "<crs:Look><rdf:Description crs:Name=\"Adobe Landscape\"><crs:Parameters><rdf:Description crs:Saturation=\"-100\"/></crs:Parameters></rdf:Description></crs:Look>")
        val (r, _, b) = c(p.lut, 200, 60, 40); assertTrue(r - b > 120)
        assertTrue(p.dropped.any { it.contains("Adobe Landscape") })
    }

    @Test fun dngAndZipAndLua() {
        val dng = ByteArray(5000) { it.toByte() } + xmp("crs:Saturation=\"-40\"").toByteArray() + ByteArray(3000) { 7 }
        assertEquals(1, PresetImport.read("x.dng", dng).presets.size)
        val lr = "s = {\n id = \"A\",\n internalName = \"Old one\",\n type = \"Develop\",\n value = {\n settings = {\n Contrast2012 = 40,\n ToneCurvePV2012 = {\n 0,\n 20,\n 255,\n 255,\n },\n ConvertToGrayscale = false,\n },\n },\n}"
        PresetImport.read("o.lrtemplate", lr.toByteArray()).presets.single().let { assertEquals("Old one", it.name); assertEquals(20f, c(it.lut, 0, 0, 0).first.toFloat(), 2f) }
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z ->
            z.putNextEntry(ZipEntry("pack/one.xmp")); z.write(xmp("crs:Contrast2012=\"30\"").toByteArray()); z.putNextEntry(ZipEntry("__MACOSX/._one.xmp")); z.write(1)
            z.putNextEntry(ZipEntry("pack/two.cube")); z.write(cube(5) { r, g, b -> Triple(b, g, r) }.toByteArray()); z.putNextEntry(ZipEntry("readme.txt")); z.write(1) } }.toByteArray()
        assertEquals(2, PresetImport.read("pack.zip", zip).presets.size)
    }

    @Test fun cubeIsReproduced() {
        val p = PresetImport.read("l.cube", cube(17) { r, g, b -> Triple(r * 0.8f + 0.1f, g, b * b) }.toByteArray()).presets.single()
        assertEquals("Test LUT", p.name)
        val (r, g, b) = c(p.lut, 100, 150, 200); assertEquals(105.5f, r.toFloat(), 1.5f); assertEquals(150f, g.toFloat(), 1.5f); assertEquals(157f, b.toFloat(), 2f)
        val back = LutFiles.parse(LutFiles.write(p.lut), "t"); assertEquals(p.lut.apply(0xFF336699.toInt()), back.apply(0xFF336699.toInt()))
    }

    @Test fun hostileOrEmptyFilesAreRefused() {
        for (t in listOf("", "hello", "LUT_3D_SIZE 99999999\n0 0 0", "LUT_3D_SIZE 2\n0 0 0", "LUT_3D_SIZE 2\n" + "0 0 NaN\n".repeat(8), xmp("crs:Sharpness=\"40\""), xmp("crs:Exposure2012=\"abc\"")))
            assertEquals(t.take(30), 0, PresetImport.read("x", t.toByteArray()).presets.size)
        // Entities are never expanded: a "billion laughs" file is just text.
        val dtd = "<!DOCTYPE x [<!ENTITY a \"aaaa\">]>" + xmp("crs:Contrast2012=\"&a;\"")
        assertEquals(0, PresetImport.read("x.xmp", dtd.toByteArray()).presets.size)
        // A zip bomb stops at the cap instead of filling the memory.
        val bomb = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("a.cube")); val k = ByteArray(1 shl 20); repeat(100) { z.write(k) } } }.toByteArray()
        assertEquals(0, PresetImport.read("b.zip", bomb).presets.size)
    }

    @Test fun smoothAndWithoutFolds() {
        val p = one("crs:Exposure2012=\"-0.35\" crs:Contrast2012=\"+35\" crs:Highlights2012=\"-80\" crs:Shadows2012=\"+70\" crs:Whites2012=\"+30\" crs:Blacks2012=\"-40\" crs:Vibrance=\"25\" crs:HueAdjustmentGreen=\"-60\" crs:SaturationAdjustmentOrange=\"-15\" crs:LuminanceAdjustmentBlue=\"-30\"")
        var prev = -1; for (i in 0..255) { val v = c(p.lut, i, i, i).second; assertTrue("grey ramp rises at $i", v >= prev - 1); prev = v }
        // A smooth hue circle has no steps.
        var last: Triple<Int, Int, Int>? = null
        for (i in 0..720) { val h = i / 2.0; val ch = { o: Double -> (128 + 70 * Math.cos(Math.toRadians(h + o))).toInt() }; val q = c(p.lut, ch(0.0), ch(-120.0), ch(120.0)); last?.let { assertTrue("$h", maxOf(abs(q.first - it.first), abs(q.second - it.second), abs(q.third - it.third)) <= 7) }; last = q }
    }

    @Test fun shelfResolves() {
        for (b in Cameras.SHELF) assertTrue(b.name, b.looks.size in 3..4)
        assertEquals("a shelf id is misspelled", 35, Cameras.SHELF.sumOf { it.looks.size })
        assertEquals(Looks.ALL.size, Cameras.SHELF.flatMap { it.looks }.distinct().size + Cameras.archive.size)
        assertEquals("Classic", Cameras.shortName(Cameras.body("leica")!!, Looks.find("leica_classic")!!))
    }

    @Test fun tuningIsPartOfTheIdentity() {
        val l = Looks.find("leica_classic")!!
        assertEquals("leica_classic", l.tuned(0.5f, 0.2f, 0.3f, floatArrayOf(1.05f, 1f, 0.95f)).baseId)
        assertNotEquals(l.tuned(1f, 0.2f, 0.3f), l.tuned(1f, 0.3f, 0.3f)); assertSame(l, l.tuned(1f))
        val n = Looks.NEUTRAL.tuned(lens = floatArrayOf(1.06f, 1f, 0.94f)); assertFalse(n.isNeutral)
        val (r, _, b) = c(n.lut, 128, 128, 128); assertTrue(r > b + 4); assertEquals(Triple(255, 255, 255), c(n.lut, 255, 255, 255))
    }
}
