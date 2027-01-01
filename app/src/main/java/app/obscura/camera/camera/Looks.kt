package app.obscura.camera.camera

/** Where a look sits in the picker. */
enum class LookCategory(val title: String) {
    NATURAL("טבעי"), CAMERA("מצלמות"), NEGATIVE("פילם צבע"), SLIDE("שקופית"), INSTANT("אינסטנט"), CINEMA("קולנוע"), MONO("שחור-לבן"),
    /** Presets the photographer imported (PresetImport). */
    USER("שלי"),
}

/**
 * A look: a recipe for the colour engine. The LUT, the fallback matrix (Android 12 preview)
 * and the swatch are derived from the recipe, so the picker shows what the look really does.
 * Names are our own; each recipe follows a published description of a film's or a camera's
 * character, never a vendor's files (docs/research/techniques.md).
 */
class Look(
    val id: String,
    val name: String,
    val note: String,
    val category: LookCategory,
    val spec: LookSpec,
    /** A measured film LUT in resources/luts (FilmLooks); otherwise the recipe is baked. */
    val lutResource: String? = null,
    /** A ready LUT (a look at reduced strength); wins over the resource and the recipe. */
    private val lutOverride: Lut? = null,
    /** An imported preset: its LUT is read from storage only when first needed. */
    private val lutLoader: (() -> Lut)? = null,
) {
    val isNeutral get() = id == "neutral"
    val lut: Lut by lazy { lutOverride ?: lutLoader?.invoke() ?: lutResource?.let(LutFiles::load) ?: LookEngine.bake(spec) }

    /** The look without its tuning suffix: what favourites and settings are keyed by. */
    val baseId get() = id.substringBefore('@').substringBefore('~').substringBefore('#')

    fun withStrength(strength: Float): Look = tuned(strength)

    /**
     * The same look as the photographer tuned it: [strength] 0..1, its own [grain] and [vignette]
     * (null = as the look has them), and [lens] colour gains (linear r, g, b) that bring the
     * active lens to the main one. The LUT is blended with the identity entry by entry; trilinear
     * lookup is linear in its entries, so this equals blending the photo before and after the
     * look. Every change is part of the id, because looks are compared and cached by id.
     */
    fun tuned(strength: Float = 1f, grain: Float? = null, vignette: Float? = null, lens: FloatArray? = null): Look {
        val st = if (isNeutral || strength >= 0.995f) 1f else if (strength <= 0.005f) 0f else strength
        val match = lens?.takeIf { g -> g.any { kotlin.math.abs(it - 1f) > 0.012f } }
        if (st == 1f && grain == null && vignette == null && match == null) return this
        if (st == 0f && grain == null && vignette == null && match == null) return Looks.NEUTRAL
        val n: Int; val d: FloatArray
        if (st == 1f && match == null) { n = lut.size; d = lut.data } else {
            val src = lut; n = src.size; d = FloatArray(src.data.size); val c = FloatArray(3)
            val at = FloatArray(3)
            for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
                val i = ((b * n + g) * n + r) * 3
                c[0] = r / (n - 1f); c[1] = g / (n - 1f); c[2] = b / (n - 1f)
                if (match == null) { at[0] = src.data[i]; at[1] = src.data[i + 1]; at[2] = src.data[i + 2] }
                else {
                    // Gains in linear light; white stays white, so skies do not take a tint.
                    for (k in 0..2) { val m = Math.pow(match[k].toDouble(), 1 / 2.2).toFloat(); c[k] = (c[k] * (m + (1f - m) * c[k] * c[k] * c[k])).coerceIn(0f, 1f) }
                    src.sample(c[0], c[1], c[2], at)
                }
                for (k in 0..2) d[i + k] = c[k] + (at[k] - c[k]) * st
            }
        }
        val g1 = grain ?: (spec.grain * st); val v1 = vignette ?: (spec.vignette * st)
        val tag = buildString {
            append(baseId)
            if (st != 1f) append('@').append((st * 100).toInt())
            if (grain != null || vignette != null) append("~g").append((g1 * 100).toInt()).append('v').append((v1 * 100).toInt())
            if (match != null) append('#').append(match.joinToString("_") { (it * 1000).toInt().toString() })
        }
        return Look(tag, name, note, category, spec.copy(grain = g1, vignette = v1), null, Lut(n, d))
    }
    val fallbackMatrix: FloatArray by lazy { LookEngine.fitMatrix(lut) }

    /** Skin, sky, foliage, red and grey pushed through the look: an honest preview. */
    val swatch: List<Int> by lazy { SWATCH_REFS.map { LookFx.apply(it, 0, 0, 2, 2, this) } }

    override fun equals(other: Any?) = other is Look && other.id == id
    override fun hashCode() = id.hashCode()

    companion object {
        private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        val SWATCH_REFS = listOf(argb(220, 163, 133), argb(102, 148, 216), argb(84, 128, 51), argb(199, 41, 36), argb(118, 118, 118))
    }
}

object Looks {
    private val warmHi = listOf(0.03f, 0.015f, -0.025f)
    private val coolSh = listOf(-0.005f, 0.01f, 0.025f)

    val NEUTRAL = Look("neutral", "Neutral", "אמת החיישן. בלי מראה.", LookCategory.NATURAL, LookSpec())

    val MEDIUM = Look("medium", "Medium Format", "טבעי ועשיר, היילייטים נגללים ברכות, עור מדויק.", LookCategory.NATURAL,
        LookSpec(contrast = 0.12f, shoulder = 0.7f, saturation = 0.96f, blacks = 0.008f,
            bands = listOf(HueBand(Hues.SKIN, 35f, sat = 0.95f, shift = 2f))))

    // ---- Colour negative ----
    val IVORY = Look("ivory400", "Ivory 400", "נגטיב פורטרטים: עור חם, פסטלי, ירוקים רכים.", LookCategory.NEGATIVE,
        LookSpec(temp = 0.25f, contrast = -0.1f, shoulder = 0.9f, blacks = 0.03f, saturation = 0.86f, highlightTint = warmHi,
            bands = listOf(HueBand(Hues.SKIN, 35f, 0.92f, -4f), HueBand(Hues.SKY, 45f, 0.85f, 6f), HueBand(Hues.FOLIAGE, 45f, 0.8f, -8f)), grain = 0.25f))

    val AMBER = Look("amber200", "Amber 200", "נגטיב צרכני חם: צהוב-זהוב, נוסטלגי, גרעיני.", LookCategory.NEGATIVE,
        LookSpec(temp = 0.5f, contrast = 0.18f, saturation = 1.1f, blacks = 0.02f, highlightTint = listOf(0.035f, 0.018f, -0.03f),
            shadowTint = listOf(0f, 0f, 0.015f), bands = listOf(HueBand(Hues.YELLOW, 40f, 1.25f), HueBand(Hues.RED, 35f, 1.1f)), grain = 0.4f))

    val VERDE = Look("verde400", "Verde 400", "נגטיב יומיומי: ירוקים קרירים, צללים ירקרקים.", LookCategory.NEGATIVE,
        LookSpec(tint = -0.3f, contrast = 0.22f, saturation = 1.05f, shadowTint = listOf(-0.01f, 0.018f, 0.01f),
            bands = listOf(HueBand(Hues.FOLIAGE, 45f, 1.2f, 6f), HueBand(Hues.SKIN, 35f, 0.9f, 5f)), grain = 0.4f))

    val CHROMA = Look("chroma100", "Chroma 100", "נגטיב רווי וחד: אדומים וכחולים עמוקים, גרעין עדין.", LookCategory.NEGATIVE,
        LookSpec(contrast = 0.35f, saturation = 1.3f, shoulder = 0.3f,
            bands = listOf(HueBand(Hues.RED, 35f, 1.25f), HueBand(Hues.SKY, 40f, 1.2f, -4f)), grain = 0.12f))

    val PASTEL = Look("pastel400", "Pastel 400", "נגטיב אוורירי: שחורים מורמים, טורקיז בשמיים ובצמחייה.", LookCategory.NEGATIVE,
        LookSpec(temp = -0.1f, contrast = -0.25f, blacks = 0.05f, shoulder = 1f, saturation = 0.8f, highlightTint = listOf(-0.01f, 0.01f, 0.02f),
            bands = listOf(HueBand(Hues.SKY, 45f, 0.9f, 12f), HueBand(Hues.FOLIAGE, 45f, 0.85f, 10f), HueBand(Hues.SKIN, 35f, 0.85f)), grain = 0.3f))

    // ---- Slide ----
    val SLIDE = Look("slide50", "Slide 50", "שקופית נוף: רוויה קיצונית, צללים עמוקים.", LookCategory.SLIDE,
        LookSpec(contrast = 0.55f, saturation = 1.45f, shoulder = 0.2f, shadowTint = listOf(0f, 0f, 0.02f),
            bands = listOf(HueBand(Hues.FOLIAGE, 45f, 1.35f, -4f), HueBand(Hues.SKY, 40f, 1.3f, -6f), HueBand(Hues.RED, 35f, 1.2f))))

    val SLIDE100 = Look("slide100", "Slide 100", "שקופית מאוזנת: נקייה, חדה, צבע נאמן.", LookCategory.SLIDE,
        LookSpec(contrast = 0.35f, saturation = 1.15f, shoulder = 0.3f))

    val CHROME64 = Look("chrome64", "Chrome 64", "שקופית קלאסית: אדומים חמים, כחולים עמוקים, ניגוד.", LookCategory.SLIDE,
        LookSpec(temp = 0.2f, contrast = 0.45f, saturation = 1.15f, shadowTint = listOf(0.01f, 0f, -0.01f),
            bands = listOf(HueBand(Hues.RED, 35f, 1.3f, lum = -0.03f), HueBand(Hues.YELLOW, 35f, 1.15f), HueBand(Hues.SKY, 40f, 1.1f, -10f),
                HueBand(Hues.FOLIAGE, 40f, 0.9f, -6f))))

    // ---- Camera colour ----
    val REPORTAGE = Look("reportage", "Reportage", "צבע דוקומנטרי: רוויה נמוכה, טונים קשים, כחול מאופק.", LookCategory.CAMERA,
        LookSpec(contrast = 0.3f, shoulder = 0.4f, saturation = 0.7f, shadowTint = listOf(0f, 0.005f, 0.015f), highlightTint = listOf(0.01f, 0.005f, -0.01f),
            bands = listOf(HueBand(Hues.SKY, 40f, 0.85f, 10f), HueBand(Hues.RED, 35f, 0.85f, -4f), HueBand(Hues.FOLIAGE, 45f, 0.7f))))

    val STREET_NEG = Look("streetneg", "Street Neg", "נגטיב רחוב: ניגוד קשה, עור חם, צללים טורקיז.", LookCategory.CAMERA,
        LookSpec(contrast = 0.5f, blacks = 0.02f, shoulder = 0.6f, saturation = 0.9f, channelContrast = listOf(0.1f, -0.05f, 0f),
            shadowTint = listOf(-0.01f, 0.015f, 0.02f), highlightTint = listOf(0.02f, 0f, -0.02f),
            bands = listOf(HueBand(Hues.SKIN, 35f, 0.85f, -6f), HueBand(Hues.SKY, 45f, 0.9f, 14f), HueBand(Hues.FOLIAGE, 45f, 0.8f, 12f),
                HueBand(Hues.RED, 30f, 1.1f, 4f))))

    val NOSTALGIA = Look("nostalgia", "Nostalgia", "זיכרון חם: היילייטים ענבריים, רכות של אלבום ישן.", LookCategory.CAMERA,
        LookSpec(temp = 0.35f, contrast = 0.15f, shoulder = 0.9f, saturation = 0.95f, blacks = 0.02f,
            highlightTint = listOf(0.04f, 0.02f, -0.03f), shadowTint = listOf(0.01f, 0f, -0.005f), bands = listOf(HueBand(Hues.RED, 35f, 1.1f))))

    val RANGEFINDER = Look("rangefinder", "Rangefinder", "מצלמת טווח-מדיד: שחורים עמוקים, אדום עשיר, מיקרו-ניגוד.", LookCategory.CAMERA,
        LookSpec(temp = 0.1f, contrast = 0.4f, shoulder = 0.5f, saturation = 0.95f, shadowTint = listOf(0f, 0f, 0.01f),
            bands = listOf(HueBand(Hues.RED, 35f, 1.15f, lum = -0.02f), HueBand(Hues.SKIN, 35f, 1f, -2f), HueBand(Hues.FOLIAGE, 45f, 0.85f, -6f),
                HueBand(Hues.SKY, 40f, 1.05f, -4f)), vignette = 0.25f))

    val POSITIVE = Look("positive", "Positive", "פוזיטיב קומפקטי: חי, רווי, צללים כחלחלים.", LookCategory.CAMERA,
        LookSpec(contrast = 0.4f, saturation = 1.2f, shadowTint = listOf(0f, 0.01f, 0.03f), highlightTint = listOf(0.02f, 0.01f, -0.01f),
            bands = listOf(HueBand(Hues.YELLOW, 35f, 1.2f, 4f), HueBand(Hues.SKY, 40f, 1.15f)), vignette = 0.3f))

    // ---- Signature camera looks (personal build: real names, our own recipes) ----
    val RICH = Look("rich", "Rich", "טבעי אבל עשיר: רוויה מלאה, צבעים עמוקים, עור חי.", LookCategory.NATURAL,
        LookSpec(contrast = 0.25f, shoulder = 0.6f, saturation = 1.18f,
            bands = listOf(HueBand(Hues.SKY, 40f, 1.15f), HueBand(Hues.FOLIAGE, 45f, 1.12f), HueBand(Hues.SKIN, 30f, 1.02f), HueBand(Hues.RED, 30f, 1.12f))))

    val LEICA_CLASSIC = Look("leica_classic", "Leica Classic", "פליז ועומק: שחורים עמוקים, היילייטים זהובים, כחולים מאופקים.", LookCategory.CAMERA,
        LookSpec(temp = 0.12f, contrast = 0.45f, shoulder = 0.8f, saturation = 0.88f, highlightTint = listOf(0.025f, 0.012f, -0.02f),
            shadowTint = listOf(0.005f, 0f, 0.008f),
            bands = listOf(HueBand(Hues.SKY, 40f, 0.8f, -6f), HueBand(Hues.RED, 35f, 1.1f, lum = -0.02f), HueBand(Hues.FOLIAGE, 45f, 0.8f, -8f)), vignette = 0.22f))

    val LEICA_CONTEMPORARY = Look("leica_contemporary", "Leica Contemporary", "חי ונקי: ניגוד חזק, כחולים צלולים, עור נאמן.", LookCategory.CAMERA,
        LookSpec(contrast = 0.5f, shoulder = 0.6f, saturation = 1.12f,
            bands = listOf(HueBand(Hues.SKY, 40f, 1.18f, 4f), HueBand(Hues.SKIN, 30f, 1f), HueBand(Hues.YELLOW, 35f, 1.08f)), vignette = 0.12f))

    val LEICA_ETERNAL = Look("leica_eternal", "Leica Eternal", "קולנועי: צללים טורקיז, עור ענברי, רוויה מאופקת.", LookCategory.CAMERA,
        LookSpec(contrast = 0.3f, shoulder = 0.9f, saturation = 0.82f, shadowTint = listOf(-0.015f, 0.01f, 0.025f), highlightTint = listOf(0.03f, 0.012f, -0.025f),
            bands = listOf(HueBand(Hues.SKIN, 35f, 1f, -4f), HueBand(Hues.FOLIAGE, 45f, 0.7f, 18f), HueBand(Hues.SKY, 40f, 0.9f, 6f)), vignette = 0.18f))

    val LEICA_MONO = Look("leica_mono", "Leica Monochrom", "שחור-לבן אצילי: שחורים עמוקים, טונים רחבים, גרעין דק.", LookCategory.MONO,
        LookSpec(contrast = 0.55f, shoulder = 0.8f, mono = listOf(0.30f, 0.60f, 0.10f), grain = 0.12f, vignette = 0.2f))

    val HASSELBLAD = Look("hasselblad_natural", "Hasselblad Natural", "פורמט בינוני: צבע מדויק, היילייטים נגללים ברכות, עור מושלם.", LookCategory.CAMERA,
        LookSpec(contrast = 0.15f, shoulder = 1.1f, saturation = 1.05f,
            bands = listOf(HueBand(Hues.SKIN, 30f, 0.98f, -2f), HueBand(Hues.SKY, 40f, 1.05f), HueBand(Hues.FOLIAGE, 45f, 0.95f, -4f))))

    val GR_POSITIVE = Look("gr_positive", "GR Positive Film", "קומפקט רחוב: צבע עז, צהובים חמים, שמיים ציאניים, פינות כהות.", LookCategory.CAMERA,
        LookSpec(contrast = 0.5f, saturation = 1.22f, shadowTint = listOf(0f, 0.005f, 0.02f),
            bands = listOf(HueBand(Hues.YELLOW, 35f, 1.25f, 6f), HueBand(Hues.SKY, 40f, 1.15f, -10f), HueBand(Hues.FOLIAGE, 45f, 1.1f, 8f), HueBand(Hues.RED, 30f, 1.15f)), vignette = 0.35f))

    val GR_NEGATIVE = Look("gr_negative", "GR Negative Film", "נגטיב עמום: ניגוד רך, שחורים מורמים, חמימות שקטה.", LookCategory.CAMERA,
        LookSpec(temp = 0.15f, contrast = -0.05f, blacks = 0.035f, shoulder = 1f, saturation = 0.78f, highlightTint = listOf(0.02f, 0.01f, -0.015f),
            bands = listOf(HueBand(Hues.SKY, 40f, 0.8f, 10f), HueBand(Hues.FOLIAGE, 45f, 0.75f, 14f))))

    val GR_HICON = Look("gr_hicon", "GR Hi-Contrast B&W", "שחור-לבן רחוב קשוח: ניגוד קיצוני, גרעין גס, פינות שחורות.", LookCategory.MONO,
        LookSpec(contrast = 1.2f, shoulder = 0.3f, mono = listOf(0.35f, 0.55f, 0.10f), grain = 0.35f, vignette = 0.45f))

    val SONY_FL = Look("sony_fl", "Sony FL", "Film Look: קריר ועמום, היילייטים צהבהבים, שחורים רכים.", LookCategory.CAMERA,
        LookSpec(temp = -0.1f, contrast = 0.2f, blacks = 0.03f, shoulder = 0.9f, saturation = 0.8f, highlightTint = listOf(0.012f, 0.018f, -0.02f),
            shadowTint = listOf(-0.005f, 0.005f, 0.015f), bands = listOf(HueBand(Hues.FOLIAGE, 45f, 0.75f, 10f), HueBand(Hues.SKIN, 30f, 0.95f))))

    val NIKON_RICH = Look("nikon_rich", "Nikon Rich Portrait", "פורטרט עשיר: עור חם וזוהר, טונים עמוקים, רקע רך.", LookCategory.CAMERA,
        LookSpec(temp = 0.12f, contrast = 0.3f, shoulder = 0.8f, saturation = 1.08f, highlightTint = listOf(0.015f, 0.006f, -0.01f),
            bands = listOf(HueBand(Hues.SKIN, 35f, 1.06f, -3f, lum = 0.02f), HueBand(Hues.RED, 30f, 1.1f), HueBand(Hues.FOLIAGE, 45f, 0.9f))))

    val CONTAX_T2 = Look("contax_t2", "Contax T2", "קומפקט פילם אגדי: זהוב, ניגוד רך, עור בהיר וחם.", LookCategory.CAMERA,
        LookSpec(temp = 0.25f, contrast = 0.1f, blacks = 0.02f, shoulder = 1f, saturation = 1f, highlightTint = listOf(0.03f, 0.018f, -0.02f),
            bands = listOf(HueBand(Hues.SKIN, 35f, 1.02f, -4f, lum = 0.02f), HueBand(Hues.SKY, 40f, 0.95f, 8f), HueBand(Hues.FOLIAGE, 45f, 0.85f, 10f)), grain = 0.1f))

    val CINESTILL = Look("cinestill800t", "CineStill 800T", "לילה עירוני: איזון טונגסטן קר, אדומים בוהקים, צללים טורקיז.", LookCategory.CINEMA,
        LookSpec(temp = -0.35f, contrast = 0.3f, shoulder = 0.8f, saturation = 1.05f, shadowTint = listOf(-0.01f, 0.012f, 0.03f),
            bands = listOf(HueBand(Hues.RED, 30f, 1.25f, 4f, lum = 0.03f), HueBand(Hues.ORANGE, 35f, 1.15f), HueBand(Hues.SKY, 45f, 1f, -8f)), grain = 0.2f))

    // ---- Cinema ----
    val CINEMA = Look("cinemaflat", "Cinema Flat", "קולנועי שטוח: רוויה נמוכה, צללים כחלחלים, מקום לנשום.", LookCategory.CINEMA,
        LookSpec(contrast = -0.35f, blacks = 0.04f, shoulder = 1f, saturation = 0.65f, shadowTint = listOf(-0.005f, 0.01f, 0.02f),
            bands = listOf(HueBand(Hues.SKIN, 35f, 0.8f), HueBand(Hues.SKY, 40f, 1f, 8f))))

    val TUNGSTEN = Look("tungsten800", "Tungsten 800", "פילם לילה קולנועי: איזון קר, אדומים בוהקים.", LookCategory.CINEMA,
        LookSpec(temp = -0.6f, contrast = 0.25f, saturation = 1.05f, highlightTint = listOf(0.03f, 0f, 0f), shadowTint = listOf(0f, 0.01f, 0.03f),
            bands = listOf(HueBand(Hues.RED, 35f, 1.25f)), grain = 0.45f))

    val BLEACH = Look("bleach", "Bleach", "עקיפת הלבנה: מתכתי, ניגוד גבוה, צבע שטוף.", LookCategory.CINEMA,
        LookSpec(contrast = 0.6f, saturation = 0.45f, shoulder = 0.2f, shadowTint = listOf(0f, 0f, 0.005f), grain = 0.2f))

    val CROSS = Look("cross", "Cross", "פיתוח צולב: היילייטים צהובים-ירוקים, צללים כחולים.", LookCategory.CINEMA,
        LookSpec(temp = 0.1f, saturation = 1.25f, channelContrast = listOf(0.2f, 0.15f, -0.2f),
            highlightTint = listOf(0.03f, 0.04f, -0.06f), shadowTint = listOf(-0.02f, 0f, 0.05f)))

    // ---- Black and white ----
    val SILVER = Look("silver400", "Silver 400", "שחור-לבן קלאסי: גרעין חי, טונים רחבים.", LookCategory.MONO,
        LookSpec(mono = listOf(0.30f, 0.59f, 0.11f), contrast = 0.35f, blacks = 0.01f, grain = 0.6f))

    val MONO_RED = Look("monored", "Mono Red", "שחור-לבן עם פילטר אדום: שמיים כהים, עננים בולטים.", LookCategory.MONO,
        LookSpec(mono = listOf(0.6f, 0.35f, 0.05f), contrast = 0.45f, grain = 0.2f))

    val NOIR = Look("noir", "Noir", "שחור-לבן עמוק: שחורים דחוסים, פינות כהות.", LookCategory.MONO,
        LookSpec(mono = listOf(0.33f, 0.55f, 0.12f), contrast = 0.6f, shoulder = 0.3f, grain = 0.25f, vignette = 0.25f))

    val SELENIUM = Look("selenium", "Selenium", "שחור-לבן מוטון: צללים קרירים, היילייטים חמים.", LookCategory.MONO,
        LookSpec(mono = listOf(0.30f, 0.59f, 0.11f), contrast = 0.15f, blacks = 0.025f, whites = 0.97f,
            shadowTint = listOf(0.035f, -0.008f, 0.05f), highlightTint = listOf(0.06f, 0.035f, -0.005f), grain = 0.3f))

    /** Our own recipes (always available) followed by the measured film LUTs. */
    val RECIPES = listOf(
        NEUTRAL, MEDIUM, IVORY, AMBER, VERDE, CHROMA, PASTEL, SLIDE, SLIDE100, CHROME64,
        RICH, LEICA_CLASSIC, LEICA_CONTEMPORARY, LEICA_ETERNAL, HASSELBLAD, GR_POSITIVE, GR_NEGATIVE, SONY_FL, NIKON_RICH, CONTAX_T2,
        REPORTAGE, STREET_NEG, NOSTALGIA, RANGEFINDER, POSITIVE, CINEMA, CINESTILL, TUNGSTEN, BLEACH, CROSS,
        LEICA_MONO, GR_HICON, SILVER, MONO_RED, NOIR, SELENIUM,
    )
    val ALL: List<Look> = RECIPES + FilmLooks.ALL

    /** Imported presets, loaded from storage at start and after each import. */
    @Volatile var user: List<Look> = emptyList()

    private val byId = ALL.associateBy { it.id }
    /** A look by its base id, built in or imported. */
    fun find(id: String?): Look? = id?.let { byId[it] ?: user.firstOrNull { u -> u.id == it } }
}

/** Reads the OBL1 LUT files written by tools/import_film_luts.py from Java resources. */
object LutFiles {
    fun load(id: String): Lut {
        return parse((LutFiles::class.java.getResourceAsStream("/luts/$id.lut") ?: error("missing LUT $id")).use { it.readBytes() }, id)
    }

    fun write(l: Lut): ByteArray {
        val out = ByteArray(5 + l.data.size * 2)
        "OBL1".forEachIndexed { i, c -> out[i] = c.code.toByte() }; out[4] = l.size.toByte()
        for (i in l.data.indices) { val v = (l.data[i].coerceIn(0f, 1f) * 65535f + 0.5f).toInt(); out[5 + 2 * i] = (v shr 8).toByte(); out[6 + 2 * i] = v.toByte() }
        return out
    }

    fun parse(bytes: ByteArray, id: String): Lut {
        require(bytes.size > 5 && String(bytes, 0, 4, Charsets.US_ASCII) == "OBL1") { "bad LUT $id" }
        val n = bytes[4].toInt() and 0xFF
        val data = FloatArray(n * n * n * 3)
        require(bytes.size == 5 + data.size * 2) { "truncated LUT $id" }
        for (i in data.indices) {
            val hi = bytes[5 + 2 * i].toInt() and 0xFF; val lo = bytes[6 + 2 * i].toInt() and 0xFF
            data[i] = ((hi shl 8) or lo) / 65535f
        }
        return Lut(n, data)
    }
}
