package app.obscura.camera.camera

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Turns other people's presets into live looks: Lightroom .xmp and .lrtemplate, the settings
 * embedded in preset DNGs (and in JPEGs exported from Lightroom), and .cube LUTs, alone or in
 * a zip. The result is a 33³ LUT plus grain and vignette, which is what the viewfinder shader
 * and the saved photo already use, so an imported preset is live before the shot.
 *
 * The files come from strangers, so nothing here runs an XML engine: no DTDs, no entities, no
 * external references, and every size is capped.
 */
object PresetImport {
    /** One imported preset. [approx] were translated roughly, [dropped] could not be. */
    class Preset(val name: String, val lut: Lut, val grain: Float, val vignette: Float, val approx: List<String>, val dropped: List<String>)

    class Result(val presets: List<Preset>, val failed: List<String>)

    const val MAX_FILE = 80 * 1024 * 1024
    private const val MAX_TEXT = 8 * 1024 * 1024
    private const val MAX_ZIP_TOTAL = 120L * 1024 * 1024
    const val MAX_PRESETS = 200

    fun read(fileName: String, bytes: ByteArray): Result {
        val ok = ArrayList<Preset>(); val bad = ArrayList<String>()
        if (isZip(bytes)) {
            var total = 0L; var entries = 0
            runCatching {
                ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                    while (ok.size < MAX_PRESETS) {
                        val e = zip.nextEntry ?: break
                        if (++entries > 2000) break
                        val n = e.name.substringAfterLast('/')
                        if (e.isDirectory || n.startsWith(".") || e.name.startsWith("__MACOSX") || !supported(n)) continue
                        // The declared size can lie (zip bomb): count what really comes out.
                        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(64 * 1024)
                        while (true) {
                            val k = zip.read(buf); if (k < 0) break
                            total += k
                            require(total <= MAX_ZIP_TOTAL && out.size() + k <= MAX_FILE) { "zip too large" }
                            out.write(buf, 0, k)
                        }
                        one(n, out.toByteArray(), ok, bad)
                    }
                }
            }.onFailure { bad += fileName }
        } else one(fileName, bytes, ok, bad)
        return Result(ok, bad)
    }

    private fun isZip(b: ByteArray) = b.size > 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() && b[2].toInt() == 3 && b[3].toInt() == 4
    private fun supported(n: String) = n.substringAfterLast('.', "").lowercase() in setOf("xmp", "cube", "dng", "lrtemplate", "jpg", "jpeg")

    private fun one(fileName: String, bytes: ByteArray, ok: MutableList<Preset>, bad: MutableList<String>) {
        val p = runCatching { parse(fileName, bytes) }.getOrNull()
        if (p != null) ok += p else bad += fileName
    }

    /** By content, not by extension: shared files often arrive with a wrong name or none. */
    private fun parse(fileName: String, bytes: ByteArray): Preset? {
        if (bytes.size > MAX_FILE) return null
        val base = fileName.substringBeforeLast('.').ifBlank { "Preset" }
        packet(bytes)?.let { return fromSettings(xmp(it), base) }
        if (bytes.size > MAX_TEXT) return null
        val text = String(bytes, Charsets.UTF_8)
        return when {
            text.contains("LUT_3D_SIZE") || text.contains("LUT_1D_SIZE") -> cube(text, base)
            text.contains("crs:") -> fromSettings(xmp(text), base)
            text.trimStart().startsWith("s = {") || text.contains("value = {") -> fromSettings(lua(text), base)
            else -> null
        }
    }

    /** The XMP packet inside a binary file (preset DNG, exported JPEG), if it has develop settings. */
    private fun packet(b: ByteArray): String? {
        var from = 0
        while (true) {
            val s = find(b, "<x:xmpmeta", from); if (s < 0) return null
            val e = find(b, "</x:xmpmeta>", s); if (e < 0 || e - s > MAX_TEXT) return null
            val t = String(b, s, e - s, Charsets.UTF_8)
            if (t.contains("crs:")) return t
            from = e
        }
    }

    private fun find(b: ByteArray, s: String, from: Int): Int {
        val p = s.toByteArray(Charsets.US_ASCII); var i = from
        outer@ while (i <= b.size - p.size) {
            for (k in p.indices) if (b[i + k] != p[k]) { i++; continue@outer }
            return i
        }
        return -1
    }

    // ---- Settings files ------------------------------------------------------------------------

    /** Lightroom develop settings: plain values, and point curves as flat x, y lists. */
    class Settings(val name: String?, val values: Map<String, String>, val curves: Map<String, FloatArray>, val profile: String?, val masks: Boolean) {
        fun f(k: String) = values[k]?.trim()?.removePrefix("+")?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
        fun has(k: String) = values[k]?.trim()?.removePrefix("+")?.toFloatOrNull() != null
        fun flag(k: String) = values[k]?.trim()?.lowercase() == "true"
    }

    private val ATTR = Regex("""crs:([A-Za-z0-9]{1,64})\s*=\s*"([^"<]{0,400})"""")
    private val ELEM = Regex("""<crs:([A-Za-z0-9]{1,64})>([^<]{0,400})</crs:""")
    private val LI = Regex("""<rdf:li[^>]{0,80}>([^<]{0,400})</rdf:li>""")
    private val CURVES = listOf("ToneCurvePV2012", "ToneCurvePV2012Red", "ToneCurvePV2012Green", "ToneCurvePV2012Blue")

    fun xmp(raw: String): Settings {
        var t = raw
        // The profile's own parameters repeat the preset's keys: take them out first.
        var profile: String? = null
        cut(t, "<crs:Look>", "</crs:Look>")?.let { (rest, block) ->
            t = rest; profile = ATTR.findAll(block).firstOrNull { it.groupValues[1] == "Name" }?.groupValues?.get(2) ?: ELEM.find(block)?.takeIf { it.groupValues[1] == "Name" }?.groupValues?.get(2)
        }
        var masks = false
        for (tag in listOf("MaskGroupBasedCorrections", "GradientBasedCorrections", "CircularGradientBasedCorrections", "PaintBasedCorrections", "RetouchAreas"))
            cut(t, "<crs:$tag>", "</crs:$tag>")?.let { (rest, block) -> t = rest; if (tag != "RetouchAreas" && block.contains("<rdf:li")) masks = true }
        val curves = HashMap<String, FloatArray>()
        for (c in CURVES) cut(t, "<crs:$c>", "</crs:$c>")?.let { (rest, block) ->
            t = rest
            val pts = LI.findAll(block).take(64).flatMap { m -> m.groupValues[1].split(',').mapNotNull { it.trim().toFloatOrNull() } }.toList()
            if (pts.size >= 4 && pts.size % 2 == 0) curves[c] = pts.toFloatArray()
        }
        val name = cut(t, "<crs:Name>", "</crs:Name>")?.second?.let { LI.find(it)?.groupValues?.get(1) ?: it.substringAfter('>').takeIf { x -> '<' !in x } }
        val v = HashMap<String, String>()
        for (m in ATTR.findAll(t)) v.putIfAbsent(m.groupValues[1], m.groupValues[2])
        for (m in ELEM.findAll(t)) v.putIfAbsent(m.groupValues[1], m.groupValues[2])
        return Settings(name?.let(::unescape), v, curves, profile?.let(::unescape) ?: v["CameraProfile"]?.takeIf { it !in listOf("Embedded", "Adobe Standard", "Adobe Color") }, masks)
    }

    /** Removes the first [open]..[close] block; the text without it, and the block. */
    private fun cut(t: String, open: String, close: String): Pair<String, String>? {
        val s = t.indexOf(open); if (s < 0) return null
        val e = t.indexOf(close, s); if (e < 0) return null
        return t.removeRange(s, e + close.length) to t.substring(s, e)
    }

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&")

    private val LUA_NUM = Regex("""\b([A-Za-z][A-Za-z0-9]{1,63})\s*=\s*("?)([-+0-9.]{1,24}|true|false)\2\s*,""")
    private val LUA_CURVE = Regex("""\b(ToneCurvePV2012(?:Red|Green|Blue)?)\s*=\s*\{([-0-9.,\s]{3,4000})\}""")
    private val LUA_TITLE = Regex("""\b(?:internalName|title)\s*=\s*"([^"]{1,200})"""")

    fun lua(t: String): Settings {
        val curves = LUA_CURVE.findAll(t).associate { m ->
            m.groupValues[1] to m.groupValues[2].split(',').mapNotNull { it.trim().toFloatOrNull() }.toFloatArray()
        }.filterValues { it.size >= 4 && it.size % 2 == 0 }
        return Settings(LUA_TITLE.find(t)?.groupValues?.get(1), LUA_NUM.findAll(t).associate { it.groupValues[1] to it.groupValues[3] }, curves, null, false)
    }

    // ---- .cube ---------------------------------------------------------------------------------

    fun cube(text: String, base: String): Preset? {
        var n3 = 0; var n1 = 0; var title: String? = null
        val lo = floatArrayOf(0f, 0f, 0f); val hi = floatArrayOf(1f, 1f, 1f)
        var data = FloatArray(0); var k = 0
        for (line0 in text.lineSequence()) {
            val line = line0.trim()
            if (line.isEmpty() || line[0] == '#') continue
            if (line[0].isLetter()) {
                val p = line.split(' ', '\t').filter { it.isNotEmpty() }
                when (p[0]) {
                    "TITLE" -> title = line.substringAfter("TITLE").trim().trim('"').take(80)
                    "LUT_3D_SIZE" -> { n3 = p.getOrNull(1)?.toIntOrNull() ?: return null; if (n3 !in 2..129 || data.isNotEmpty()) return null; data = FloatArray(n3 * n3 * n3 * 3) }
                    "LUT_1D_SIZE" -> { n1 = p.getOrNull(1)?.toIntOrNull() ?: return null; if (n1 !in 2..65536 || data.isNotEmpty()) return null; data = FloatArray(n1 * 3) }
                    "DOMAIN_MIN" -> for (i in 0..2) lo[i] = p.getOrNull(i + 1)?.toFloatOrNull() ?: return null
                    "DOMAIN_MAX" -> for (i in 0..2) hi[i] = p.getOrNull(i + 1)?.toFloatOrNull() ?: return null
                    "LUT_3D_INPUT_RANGE", "LUT_1D_INPUT_RANGE" -> for (i in 0..2) { lo[i] = p.getOrNull(1)?.toFloatOrNull() ?: return null; hi[i] = p.getOrNull(2)?.toFloatOrNull() ?: return null }
                }
                continue
            }
            val p = line.split(' ', '\t').filter { it.isNotEmpty() }
            if (p.size < 3 || k + 3 > data.size) return null
            for (i in 0..2) data[k++] = (p[i].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null).coerceIn(0f, 1f)
        }
        if (data.isEmpty() || k != data.size || (0..2).any { hi[it] - lo[it] < 1e-4f }) return null
        val size = LookEngine.LUT_SIZE; val out = FloatArray(size * size * size * 3); val c = FloatArray(3)
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
            c[0] = r / (size - 1f); c[1] = g / (size - 1f); c[2] = b / (size - 1f)
            for (i in 0..2) c[i] = ((c[i] - lo[i]) / (hi[i] - lo[i])).coerceIn(0f, 1f)
            val o = ((b * size + g) * size + r) * 3
            if (n3 > 0) sample3(data, n3, c, out, o)
            else for (i in 0..2) { val x = c[i] * (n1 - 1); val j = x.toInt().coerceAtMost(n1 - 2); val f = x - j; out[o + i] = data[j * 3 + i] * (1 - f) + data[j * 3 + 3 + i] * f }
        }
        val lut = Lut(size, out)
        // A LUT made for log video crushes an ordinary picture: say so instead of a bad surprise.
        val dark = grey(lut, 0.18f); val light = grey(lut, 0.66f)
        val approx = if (dark < 0.035f && light > 0.93f) listOf("LUT לווידאו Log: בצילום רגיל ייראה קשה מדי. הורד עוצמה") else emptyList()
        return Preset((title?.takeIf { it.isNotBlank() && !it.startsWith("Generate", true) } ?: base).take(60), lut, 0f, 0f, approx, emptyList())
    }

    private fun sample3(d: FloatArray, n: Int, c: FloatArray, out: FloatArray, o: Int) {
        val x = c[0] * (n - 1); val y = c[1] * (n - 1); val z = c[2] * (n - 1)
        val i = x.toInt().coerceAtMost(n - 2); val j = y.toInt().coerceAtMost(n - 2); val k = z.toInt().coerceAtMost(n - 2)
        val fx = x - i; val fy = y - j; val fz = z - k
        for (ch in 0..2) {
            var s = 0f
            for (dz in 0..1) for (dy in 0..1) for (dx in 0..1)
                s += d[(((k + dz) * n + j + dy) * n + i + dx) * 3 + ch] * (if (dx == 1) fx else 1 - fx) * (if (dy == 1) fy else 1 - fy) * (if (dz == 1) fz else 1 - fz)
            out[o + ch] = s
        }
    }

    /** Luma of the look's answer to a grey of display value [v]. */
    fun grey(l: Lut, v: Float): Float {
        val p = (v * 255).toInt().coerceIn(0, 255); val q = l.apply((0xFF shl 24) or (p * 0x010101))
        return (0.2126f * ((q shr 16) and 0xFF) + 0.7152f * ((q shr 8) and 0xFF) + 0.0722f * (q and 0xFF)) / 255f
    }

    // ---- Lightroom settings -> LUT -------------------------------------------------------------

    fun fromSettings(s: Settings, base: String): Preset? {
        if (s.values.isEmpty() && s.curves.isEmpty()) return null
        val dev = Develop(s)
        if (!dev.any) return null
        val n = LookEngine.LUT_SIZE; val d = FloatArray(n * n * n * 3); val c = FloatArray(3)
        for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
            c[0] = r / (n - 1f); c[1] = g / (n - 1f); c[2] = b / (n - 1f)
            dev.run(c); System.arraycopy(c, 0, d, ((b * n + g) * n + r) * 3, 3)
        }
        val approx = ArrayList<String>(); val drop = ArrayList<String>()
        if (s.f("Highlights2012") != 0f || s.f("Shadows2012") != 0f) approx += "Highlights/Shadows"
        if (s.f("Clarity2012") != 0f) approx += "Clarity"
        if (s.f("Dehaze") != 0f) approx += "Dehaze"
        if (s.profile != null) drop += "פרופיל ${s.profile.take(24)}"
        if (s.masks) drop += "מסכות"
        if (s.f("Texture") != 0f) drop += "Texture"
        if (s.f("PostCropVignetteAmount") > 0f) drop += "וינייטה בהירה"
        val name = (s.name?.takeIf { it.isNotBlank() } ?: base).take(60)
        return Preset(name, Lut(n, d), (s.f("GrainAmount") / 100f * 0.7f).coerceIn(0f, 1f), (-s.f("PostCropVignetteAmount") / 100f).coerceIn(0f, 1f), approx, drop)
    }

    /**
     * Lightroom's develop order on one colour, as far as one colour can know it. Adobe does not
     * publish its maths: the structure (order, hue-preserving tone curve, hue bands, split by
     * luminance) is known, the amounts are fitted by eye and by the documented end points.
     */
    private class Develop(s: Settings) {
        private val wb = FloatArray(3) { 1f }
        private val gain = 2f.pow(s.f("Exposure2012").coerceIn(-5f, 5f) + s.f("Exposure").let { if (s.has("Exposure2012")) 0f else it.coerceIn(-4f, 4f) })
        private val tone = FloatArray(N)
        private val chan: Array<FloatArray?>
        private val hue = FloatArray(8); private val sat = FloatArray(8); private val lum = FloatArray(8); private val grey = FloatArray(8)
        private val mono = s.flag("ConvertToGrayscale")
        private val saturation = s.f("Saturation") / 100f
        private val vibrance = s.f("Vibrance") / 100f
        private val dehaze = s.f("Dehaze").coerceIn(-100f, 100f) / 100f
        private val cal = FloatArray(9); private val calOn: Boolean
        private val shTint: FloatArray; private val miTint: FloatArray; private val hiTint: FloatArray; private val glTint: FloatArray
        private val shLum: Float; private val miLum: Float; private val hiLum: Float; private val glLum: Float
        private val balance: Float
        /** Whether the preset changes colour or tone at all (a sharpening preset does not). */
        val any: Boolean

        init {
            // White balance. Our camera has already neutralised the scene, so an absolute value
            // is read as its difference from daylight, which is what the preset's maker saw.
            var mired = 0f; var green = 0f
            if (s.has("Temperature") && s.values["WhiteBalance"] != "As Shot" && s.values["WhiteBalance"] != "Auto") {
                val k = s.f("Temperature").coerceIn(2000f, 50000f); mired = (1e6f / 5500f - 1e6f / k).coerceIn(-70f, 70f); green = (s.f("Tint") - 8f).coerceIn(-60f, 60f) * 0.003f
            } else if (s.has("IncrementalTemperature") || s.has("IncrementalTint")) { mired = s.f("IncrementalTemperature").coerceIn(-100f, 100f) * 0.6f; green = s.f("IncrementalTint").coerceIn(-100f, 100f) * 0.0028f }
            if (mired != 0f || green != 0f) {
                wb[0] = exp(0.0047f * mired); wb[2] = exp(-0.0047f * mired); wb[1] = exp(-green)
                val y = 0.2126f * wb[0] + 0.7152f * wb[1] + 0.0722f * wb[2]; for (i in 0..2) wb[i] /= y
            }

            // All tone controls on one table, display in, display out.
            val con = s.f("Contrast2012").coerceIn(-100f, 100f) / 100f + s.f("Clarity2012").coerceIn(-100f, 100f) / 100f * 0.18f
            val hi = s.f("Highlights2012").coerceIn(-100f, 100f) / 100f; val sh = s.f("Shadows2012").coerceIn(-100f, 100f) / 100f
            val wh = s.f("Whites2012").coerceIn(-100f, 100f) / 100f; val bl = s.f("Blacks2012").coerceIn(-100f, 100f) / 100f
            val ps = s.f("ParametricShadows") / 100f; val pd = s.f("ParametricDarks") / 100f; val pl = s.f("ParametricLights") / 100f; val ph = s.f("ParametricHighlights") / 100f
            fun split(k: String, d: Float) = (if (s.has(k)) s.f(k) else d).coerceIn(5f, 95f) / 100f
            val s1 = split("ParametricShadowSplit", 25f); val s2 = max(s1 + 0.05f, split("ParametricMidtoneSplit", 50f)); val s3 = max(s2 + 0.05f, split("ParametricHighlightSplit", 75f))
            val curve = s.curves["ToneCurvePV2012"]?.let(::spline)
            var prev = 0f
            for (i in 0 until N) {
                val x = i / (N - 1f); var y = x
                if (con != 0f) { val a = sigmoid(-0.5f); val b = sigmoid(0.5f); y += con * 0.75f * ((sigmoid(x - 0.5f) - a) / (b - a) - x) }
                y += hi * 0.13f * bump(x, 0.38f, 0.76f, 1f) + sh * 0.13f * bump(x, 0f, 0.26f, 0.64f)
                y += wh * 0.14f * x * x * x + bl * 0.09f * (1 - x).pow(4)
                if (dehaze != 0f) y -= dehaze * 0.11f * (1 - x) * (1 - x) * (0.35f + x)
                y += 0.11f * (ps * bump(y, 0f, s1 * 0.6f, s2) + pd * bump(y, 0f, (s1 + s2) / 2, s3) + pl * bump(y, s1, (s2 + s3) / 2, 1f) + ph * bump(y, s2, (s3 + 1f) / 2, 1f))
                y = y.coerceIn(0f, 1f)
                if (curve != null) y = at(curve, y)
                // A tone curve never folds back (negative point curves are the user's own choice).
                if (curve == null) { y = max(y, prev); prev = y }
                tone[i] = y.coerceIn(0f, 1f)
            }
            chan = Array(3) { i -> s.curves["ToneCurvePV2012" + listOf("Red", "Green", "Blue")[i]]?.let(::spline)?.takeIf { c -> c.indices.any { abs(c[it] - it / (N - 1f)) > 0.004f } } }

            for ((i, n) in BANDS.withIndex()) {
                hue[i] = s.f("HueAdjustment$n").coerceIn(-100f, 100f) / 100f; sat[i] = s.f("SaturationAdjustment$n").coerceIn(-100f, 100f) / 100f
                lum[i] = s.f("LuminanceAdjustment$n").coerceIn(-100f, 100f) / 100f; grey[i] = s.f("GrayMixer$n").coerceIn(-100f, 100f) / 100f
            }

            // Calibration: each primary turned towards a neighbour, and made purer or weaker.
            var on = false
            for (i in 0..2) {
                val nm = listOf("Red", "Green", "Blue")[i]
                val h = s.f("${nm}Hue").coerceIn(-100f, 100f) / 100f; val q = s.f("${nm}Saturation").coerceIn(-100f, 100f) / 100f
                if (h != 0f || q != 0f) on = true
                cal[i * 3 + i] += 1f
                val next = (i + 1) % 3; val before = (i + 2) % 3
                if (h > 0) cal[next * 3 + i] += 0.28f * h else cal[before * 3 + i] += -0.28f * h
                cal[next * 3 + i] -= 0.13f * q; cal[before * 3 + i] -= 0.13f * q
            }
            for (r in 0..2) { val t = cal[r * 3] + cal[r * 3 + 1] + cal[r * 3 + 2]; for (c in 0..2) cal[r * 3 + c] /= max(0.2f, t) }
            calOn = on

            fun tint(h: String, q: String): FloatArray {
                val a = s.f(q).coerceIn(0f, 100f) / 100f; if (a == 0f) return FloatArray(3)
                val t = hueRgb(s.f(h)); val y = 0.2126f * t[0] + 0.7152f * t[1] + 0.0722f * t[2]
                return FloatArray(3) { (t[it] - y) * a * 0.3f }
            }
            shTint = tint("SplitToningShadowHue", "SplitToningShadowSaturation"); hiTint = tint("SplitToningHighlightHue", "SplitToningHighlightSaturation")
            miTint = tint("ColorGradeMidtoneHue", "ColorGradeMidtoneSat"); glTint = tint("ColorGradeGlobalHue", "ColorGradeGlobalSat")
            shLum = s.f("ColorGradeShadowLum") / 100f * 0.12f; miLum = s.f("ColorGradeMidtoneLum") / 100f * 0.12f
            hiLum = s.f("ColorGradeHighlightLum") / 100f * 0.12f; glLum = s.f("ColorGradeGlobalLum") / 100f * 0.12f
            balance = s.f("SplitToningBalance").coerceIn(-100f, 100f) / 100f

            val c = FloatArray(3); var diff = 0f
            for (p in PROBES) { for (i in 0..2) c[i] = p[i]; run(c); for (i in 0..2) diff = max(diff, abs(c[i] - p[i])) }
            any = diff > 0.004f || s.f("GrainAmount") > 0f || s.f("PostCropVignetteAmount") < 0f
        }

        fun run(c: FloatArray) {
            // Linear light: white balance, calibration, exposure.
            val neutralLight = gain == 1f && !calOn && wb[0] == wb[1] && wb[1] == wb[2]
            if (!neutralLight) {
                for (i in 0..2) c[i] = lin(c[i]) * wb[i]
                if (calOn) { val r = c[0]; val g = c[1]; val b = c[2]; for (i in 0..2) c[i] = max(0f, cal[i * 3] * r + cal[i * 3 + 1] * g + cal[i * 3 + 2] * b) }
                for (i in 0..2) {
                    val x = c[i]
                    // Brightening rolls off into white instead of clipping; darkening is plain.
                    val y = if (gain <= 1f || x <= 0f) x * gain else gain * x / (1f + (gain * gain * gain - 1f) * x * x * x).pow(1f / 3f)
                    c[i] = disp(y.coerceIn(0f, 1f))
                }
            }
            // Tone: the largest and smallest channel go through the curve, the middle one keeps
            // its place between them, so contrast does not twist hues.
            val hiV = max(c[0], max(c[1], c[2])); val loV = min(c[0], min(c[1], c[2]))
            val th = at(tone, hiV); val tl = at(tone, loV)
            for (i in 0..2) c[i] = if (hiV - loV < 1e-5f) th else tl + (c[i] - loV) / (hiV - loV) * (th - tl)
            for (i in 0..2) chan[i]?.let { c[i] = at(it, c[i]) }

            // Colour mixer.
            val mx = max(c[0], max(c[1], c[2])); val mn = min(c[0], min(c[1], c[2])); val chroma = mx - mn
            var y = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
            if (chroma > 1e-4f) {
                var h = when (mx) { c[0] -> ((c[1] - c[2]) / chroma) % 6f; c[1] -> (c[2] - c[0]) / chroma + 2f; else -> (c[0] - c[1]) / chroma + 4f } * 60f
                if (h < 0) h += 360f
                var j = 7; for (i in 0 until 7) if (h >= CENTRES[i] && h < CENTRES[i + 1]) { j = i; break }
                val a0 = CENTRES[j]; val a1 = if (j == 7) 360f else CENTRES[j + 1]; val k = (j + 1) % 8
                val w = ((h - a0) / (a1 - a0)).let { it * it * (3 - 2 * it) }
                fun mix(t: FloatArray) = t[j] * (1 - w) + t[k] * w
                // Near-grey colours have no reliable hue: fade the mixer out there.
                val trust = (chroma * 6f).coerceAtMost(1f)
                if (mono) y += mix(grey) * chroma * 0.55f
                else {
                    val dh = mix(hue) * 30f * trust
                    if (dh != 0f) {
                        val t = hueRgb(h + dh); for (i in 0..2) c[i] = mn + t[i] * chroma
                        val ny = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]; for (i in 0..2) c[i] += y - ny
                    }
                    var f = 1f + mix(sat) * trust
                    // Vibrance: dull colours first, skin last.
                    if (vibrance != 0f) { val skin = bump(h, 0f, 25f, 55f); f *= 1f + vibrance * (1f - chroma).let { it * it } * (1f - 0.55f * skin) }
                    f *= (1f + saturation) * (1f + 0.22f * dehaze)
                    val dy = mix(lum) * 0.24f * trust * chroma.pow(0.5f)
                    for (i in 0..2) c[i] = y + (c[i] - y) * max(0f, f) + dy
                    y += dy
                }
            }
            if (mono) for (i in 0..2) c[i] = y

            // Colour grading by luminance.
            val l = y.coerceIn(0f, 1f); val m = 0.5f + balance * -0.35f
            val sh = (1f - l / (m + 0.35f)).coerceIn(0f, 1f).let { it * (1.4f - 0.4f * it) }; val hi = ((l - (m - 0.35f)) / (1f - m + 0.35f)).coerceIn(0f, 1f).let { it * (1.4f - 0.4f * it) }
            val mid = 4f * l * (1f - l)
            // Pure black and pure white stay clean, as in Lightroom.
            val keep = min(1f, min(l, 1f - l) * 8f) * 0.75f + 0.25f
            for (i in 0..2) c[i] = (c[i] + (shTint[i] * sh + miTint[i] * mid + hiTint[i] * hi + glTint[i]) * keep + shLum * sh * (0.3f + l) + miLum * mid + hiLum * hi * l + glLum).coerceIn(0f, 1f)
        }
    }

    private const val N = 1024
    private val BANDS = listOf("Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta")
    private val CENTRES = floatArrayOf(0f, 30f, 60f, 120f, 180f, 225f, 270f, 315f)
    private val PROBES = ArrayList<FloatArray>().apply {
        for (r in listOf(0f, 0.3f, 0.7f, 1f)) for (g in listOf(0f, 0.3f, 0.7f, 1f)) for (b in listOf(0f, 0.3f, 0.7f, 1f)) add(floatArrayOf(r, g, b))
    }

    private fun lin(v: Float) = if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    private fun disp(v: Float) = if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1 / 2.4f) - 0.055f
    private fun at(t: FloatArray, x: Float): Float { val p = x.coerceIn(0f, 1f) * (N - 1); val i = p.toInt().coerceAtMost(N - 2); val f = p - i; return t[i] * (1 - f) + t[i + 1] * f }

    private fun sigmoid(t: Float) = 1f / (1f + exp(-6.5f * t))

    /** Raised cosine: 0 at [a] and [b], 1 at [c]. */
    private fun bump(x: Float, a: Float, c: Float, b: Float): Float = when {
        x <= a || x >= b -> 0f
        x < c -> 0.5f - 0.5f * cos(PI.toFloat() * (x - a) / (c - a))
        else -> 0.5f + 0.5f * cos(PI.toFloat() * (x - c) / (b - c))
    }

    /** Fully saturated colour of a hue in degrees, 0..1. */
    private fun hueRgb(h0: Float): FloatArray {
        val h = ((h0 % 360f) + 360f) % 360f / 60f; val x = 1f - abs(h % 2f - 1f)
        return when (h.toInt()) { 0 -> floatArrayOf(1f, x, 0f); 1 -> floatArrayOf(x, 1f, 0f); 2 -> floatArrayOf(0f, 1f, x); 3 -> floatArrayOf(0f, x, 1f); 4 -> floatArrayOf(x, 0f, 1f); else -> floatArrayOf(1f, 0f, x) }
    }

    /** Point curve (x, y in 0..255) as a table: monotone cubic, so it never overshoots. */
    private fun spline(p: FloatArray): FloatArray {
        val pts = (0 until p.size / 2).map { (p[it * 2] / 255f).coerceIn(0f, 1f) to (p[it * 2 + 1] / 255f).coerceIn(0f, 1f) }.sortedBy { it.first }.distinctBy { it.first }
        if (pts.size < 2) return FloatArray(N) { it / (N - 1f) }
        val n = pts.size; val d = FloatArray(n - 1) { (pts[it + 1].second - pts[it].second) / (pts[it + 1].first - pts[it].first) }
        val m = FloatArray(n) { i -> when { i == 0 -> d[0]; i == n - 1 -> d[n - 2]; d[i - 1] * d[i] <= 0f -> 0f; else -> 2f * d[i - 1] * d[i] / (d[i - 1] + d[i]) } }
        for (i in 0 until n - 1) { if (d[i] == 0f) { m[i] = 0f; m[i + 1] = 0f } else { val a = m[i] / d[i]; val b = m[i + 1] / d[i]; val q = a * a + b * b; if (q > 9f) { val t = 3f / kotlin.math.sqrt(q); m[i] = t * a * d[i]; m[i + 1] = t * b * d[i] } } }
        return FloatArray(N) { k ->
            val x = k / (N - 1f)
            when {
                x <= pts[0].first -> pts[0].second
                x >= pts[n - 1].first -> pts[n - 1].second
                else -> {
                    var i = 0; while (x > pts[i + 1].first) i++
                    val h = pts[i + 1].first - pts[i].first; val t = (x - pts[i].first) / h; val t2 = t * t; val t3 = t2 * t
                    ((2 * t3 - 3 * t2 + 1) * pts[i].second + (t3 - 2 * t2 + t) * h * m[i] + (-2 * t3 + 3 * t2) * pts[i + 1].second + (t3 - t2) * h * m[i + 1]).coerceIn(0f, 1f)
                }
            }
        }
    }
}
