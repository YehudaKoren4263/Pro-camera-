package app.obscura.camera.time

import android.graphics.Bitmap
import android.media.Image

/** Android glue for the time engine: camera images in, bitmaps out. */
object YuvImages {

    /** Copies a YUV_420_888 image into tight planes, whatever its row and pixel strides. */
    fun copy(img: Image): YuvFrame {
        val w = img.width and 1.inv(); val h = img.height and 1.inv()
        val yp = img.planes[0]; val up = img.planes[1]; val vp = img.planes[2]
        val y = ByteArray(w * h)
        val yb = yp.buffer; val yRow = yp.rowStride
        if (yp.pixelStride == 1) {
            for (r in 0 until h) { yb.position(r * yRow); yb.get(y, r * w, w) }
        } else {
            for (r in 0 until h) for (c in 0 until w) y[r * w + c] = yb.get(r * yRow + c * yp.pixelStride)
        }
        val cw = w / 2; val ch = h / 2
        val u = ByteArray(cw * ch); val v = ByteArray(cw * ch)
        val ub = up.buffer; val vb = vp.buffer
        val uRow = up.rowStride; val vRow = vp.rowStride; val uPix = up.pixelStride; val vPix = vp.pixelStride
        for (r in 0 until ch) {
            val uo = r * uRow; val vo = r * vRow; val o = r * cw
            for (c in 0 until cw) {
                u[o + c] = ub.get(uo + c * uPix)
                v[o + c] = vb.get(vo + c * vPix)
            }
        }
        return YuvFrame(w, h, y, u, v).also { it.timestampNs = img.timestamp }
    }

    /** A bitmap as a planar frame (BT.601 full range, the inverse of Render.argb). */
    fun fromBitmap(bmp: Bitmap): YuvFrame {
        val w = bmp.width and 1.inv(); val h = bmp.height and 1.inv(); val cw = w / 2
        val y = ByteArray(w * h); val u = ByteArray(cw * (h / 2)); val v = ByteArray(u.size)
        java.util.stream.IntStream.range(0, h / 2).parallel().forEach { r ->
            val px = IntArray(w * 2); bmp.getPixels(px, 0, w, 0, r * 2, w, 2)
            for (c in 0 until cw) {
                var us = 0f; var vs = 0f
                for (k in 0 until 4) {
                    val x = c * 2 + (k and 1); val yy = k shr 1; val p = px[yy * w + x]
                    val rr = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
                    val l = 0.299f * rr + 0.587f * g + 0.114f * b
                    y[(r * 2 + yy) * w + x] = (l + 0.5f).toInt().coerceIn(0, 255).toByte()
                    us += (b - l) / 1.772f; vs += (rr - l) / 1.402f
                }
                u[r * cw + c] = (128.5f + us / 4).toInt().coerceIn(0, 255).toByte(); v[r * cw + c] = (128.5f + vs / 4).toInt().coerceIn(0, 255).toByte()
            }
        }
        return YuvFrame(w, h, y, u, v)
    }

    /**
     * Upright bitmap of [f] with the look applied, built row by row: one bitmap is the only
     * full-size allocation (48 MB at 12.6 MP, against ~190 MB for array + copies + rotation).
     */
    fun toBitmap(f: YuvFrame, rotationDegrees: Int, look: app.obscura.camera.camera.Look? = null, step: Int = 1): Bitmap {
        val (w, h) = Render.outSize(f.w, f.h, rotationDegrees, step)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Render.rows(f, rotationDegrees, look, step) { y, row -> bmp.setPixels(row, 0, w, 0, y, w, 1) }
        return bmp
    }

    /** Double exposure straight into one upright bitmap. */
    fun blendToBitmap(a: YuvFrame, b: YuvFrame, mode: Blend, rotationDegrees: Int, look: app.obscura.camera.camera.Look? = null): Bitmap {
        val (w, h) = Render.outSize(a.w, a.h, rotationDegrees)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Render.blendRows(a, b, mode, rotationDegrees, look) { y, row -> bmp.setPixels(row, 0, w, 0, y, w, 1) }
        return bmp
    }
}
