package app.obscura.camera.camera

import android.content.Context
import java.io.File
import java.security.MessageDigest

/** Imported presets in the app's private storage: one LUT and one small text file each. */
class PresetStore(context: Context) {
    private val dir = File(context.filesDir, "presets")
    private val idOk = Regex("u[0-9a-f]{16}")

    fun load(): List<Look> = (dir.listFiles { f -> f.name.endsWith(".txt") } ?: emptyArray()).sortedByDescending { it.lastModified() }.mapNotNull { f ->
        runCatching {
            val id = f.name.removeSuffix(".txt"); require(idOk.matches(id))
            val l = f.readLines(); look(id, l[0], l[1], l[2].toFloat(), l[3].toFloat())
        }.getOrNull()
    }

    private fun look(id: String, name: String, note: String, grain: Float, vignette: Float) = Look(
        id, name, note, LookCategory.USER, LookSpec(grain = grain, vignette = vignette),
        // A damaged file must not take the camera down with it.
        lutLoader = { runCatching { LutFiles.parse(File(dir, "$id.lut").readBytes(), id) }.getOrElse { LookEngine.bake(LookSpec()) } },
    )

    /** The same preset imported twice stays one preset (the id is a hash of its content). */
    fun save(p: PresetImport.Preset): Look {
        dir.mkdirs()
        val bytes = LutFiles.write(p.lut)
        val md = MessageDigest.getInstance("SHA-256"); md.update(p.name.toByteArray()); md.update(bytes)
        val id = "u" + md.digest().take(8).joinToString("") { "%02x".format(it) }
        fun line(s: String) = s.replace('\n', ' ').replace('\r', ' ').trim()
        val note = listOfNotNull(
            if (p.dropped.isNotEmpty()) "לא עבר: " + p.dropped.joinToString(", ") else null,
            if (p.approx.isNotEmpty()) "בקירוב: " + p.approx.joinToString(", ") else null,
        ).joinToString(" · ").ifEmpty { "עבר במלואו" }
        File(dir, "$id.lut").writeBytes(bytes)
        File(dir, "$id.txt").writeText(listOf(line(p.name).ifEmpty { "Preset" }, line(note), p.grain.toString(), p.vignette.toString()).joinToString("\n"))
        return look(id, line(p.name).ifEmpty { "Preset" }, line(note), p.grain, p.vignette)
    }

    fun delete(id: String) { if (idOk.matches(id)) { File(dir, "$id.txt").delete(); File(dir, "$id.lut").delete() } }
}

/** The two renderings behind a photo taken with the processing dial, kept so it can be turned later. */
class DialStore(context: Context) {
    private val root = File(context.filesDir, "dial")
    class Entry(val vendor: File, val natural: File, val lookId: String, val dial: Float, val retouch: Float, private val meta: File) {
        fun setDial(v: Float) = runCatching { meta.writeText("$lookId\n$v\n$retouch") }
    }

    private fun dir(photo: Long) = File(root, photo.toString())
    fun has(photo: Long) = File(dir(photo), "meta").exists()

    fun get(photo: Long): Entry? = runCatching {
        val d = dir(photo); val l = File(d, "meta").readLines()
        Entry(File(d, "v.jpg"), File(d, "n.jpg"), l[0], l[1].toFloat(), l[2].toFloat(), File(d, "meta"))
    }.getOrNull()

    /** [natural] writes the second picture; the entry exists only once both files are complete. */
    fun put(photo: Long, vendor: ByteArray, lookId: String, dial: Float, retouch: Float, natural: (File) -> Unit): Entry? {
        val d = dir(photo); d.mkdirs()
        return try {
            File(d, "v.jpg").writeBytes(vendor); natural(File(d, "n.jpg"))
            File(d, "meta").writeText("$lookId\n$dial\n$retouch"); trim(); get(photo)
        } catch (e: Throwable) { d.deleteRecursively(); throw e }
    }

    private fun trim() { root.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP)?.forEach { it.deleteRecursively() } }
    companion object { const val KEEP = 20 }
}
