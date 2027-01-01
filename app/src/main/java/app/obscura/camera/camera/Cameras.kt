package app.obscura.camera.camera

/**
 * The shelf: looks grouped the way a photographer thinks of them, as cameras you pick up. Up to
 * four looks each; everything else is in the film archive, and imported presets have their own.
 */
class CameraBody(val id: String, val name: String, val tagline: String, private val lookIds: List<String>) {
    val looks: List<Look> get() = when (id) {
        Cameras.MINE -> Looks.user
        Cameras.ARCHIVE -> Cameras.archive
        else -> lookIds.mapNotNull(Looks::find)
    }
}

object Cameras {
    const val MINE = "mine"
    const val ARCHIVE = "archive"

    val SHELF = listOf(
        CameraBody("natural", "Natural", "נאמן ונקי", listOf("neutral", "medium", "ivory400", "rich")),
        CameraBody("leica", "Leica M", "עומק וזהב", listOf("leica_classic", "leica_contemporary", "leica_eternal", "leica_mono")),
        CameraBody("hasselblad", "Hasselblad", "רך ומדויק", listOf("hasselblad_natural", "portra160", "fuji400h")),
        CameraBody("gr", "Ricoh GR", "רחוב, נועז", listOf("gr_positive", "gr_negative", "gr_hicon")),
        CameraBody("fuji", "Fujifilm", "צבעי פילם", listOf("fx_classic_chrome", "fx_velvia", "fx_astia", "fx_acros")),
        CameraBody("contax", "Contax T2", "חמים ורך", listOf("contax_t2", "portra400", "ektar100")),
        CameraBody("cinestill", "CineStill", "לילה קולנועי", listOf("cinestill800t", "kodak2383", "fuji3513")),
        CameraBody("kodak", "Kodak", "קלאסיקה חמה", listOf("kodachrome64", "portra800", "ektachrome_vs", "elite400")),
        CameraBody("polaroid", "Polaroid", "אינסטנט דהוי", listOf("polaroid669", "px70", "fp100c")),
        CameraBody("mono", "Monochrom", "שחור-לבן", listOf("trix400", "noir", "monored", "hp5")),
    )
    private val MINE_BODY = CameraBody(MINE, "הפריסטים שלי", "מיובאים", emptyList())
    private val ARCHIVE_BODY = CameraBody(ARCHIVE, "ארכיון הפילמים", "", emptyList())

    val archive: List<Look> by lazy { val onShelf = SHELF.flatMap { b -> b.looks.map { it.id } }.toSet(); Looks.ALL.filter { it.id !in onShelf } }

    fun body(id: String?): CameraBody? = when (id) { null -> null; MINE -> MINE_BODY; ARCHIVE -> ARCHIVE_BODY; else -> SHELF.firstOrNull { it.id == id } }

    /** The camera a look belongs to: where a swipe on the viewfinder moves. */
    fun of(look: Look): CameraBody = when {
        look.category == LookCategory.USER -> MINE_BODY
        else -> SHELF.firstOrNull { b -> b.looks.any { it.id == look.baseId } } ?: ARCHIVE_BODY
    }

    /** The looks a swipe steps through: the camera's, or the same kind of film in the archive. */
    fun neighbours(look: Look): List<Look> = of(look).let { b -> if (b.id == ARCHIVE) b.looks.filter { it.category == look.category } else b.looks }

    /** "Leica M Classic" inside the Leica camera is just "Classic". */
    fun shortName(body: CameraBody, look: Look): String {
        val first = body.name.substringBefore(' ')
        val rest = look.name.removePrefix("${body.name} ").removePrefix("$first ").removePrefix(if (first == "Fujifilm") "Fuji " else "").trim()
        return rest.ifEmpty { look.name }
    }
}
