package com.cameraconnect

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream

/** Builds a screen-sized preview from a downloaded file: the JPEG itself, or the largest JPEG embedded in a RAW. */
object Preview {
    private const val MAX = 2400

    fun decode(bytes: ByteArray, ext: String): Bitmap? {
        val orientation = runCatching { ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
        val bmp = (if (ext == "jpg" || ext == "jpeg") sampled(bytes, 0) else bestEmbedded(bytes)) ?: return null
        val deg = when (orientation) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f }
        return if (deg == 0f) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
    }

    private fun bounds(b: ByteArray, off: Int): Long {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, off, b.size - off, o)
        return if (o.outWidth > 0) o.outWidth.toLong() * o.outHeight else 0
    }

    private fun sampled(b: ByteArray, off: Int, max: Int = MAX): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(b, off, b.size - off, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / s > max) s *= 2
        return BitmapFactory.decodeByteArray(b, off, b.size - off, BitmapFactory.Options().apply { inSampleSize = s })
    }

    /** Largest JPEG found anywhere in [b] (RAW previews, live-view frames with a header in front). */
    fun largestJpeg(b: ByteArray, max: Int = MAX): Bitmap? = bestEmbedded(b, max)

    private fun bestEmbedded(b: ByteArray, max: Int = MAX): Bitmap? {
        var best = -1; var area = 0L; var i = 0
        while (i < b.size - 3) {
            if (b[i] == 0xFF.toByte() && b[i + 1] == 0xD8.toByte() && b[i + 2] == 0xFF.toByte()) {
                val a = bounds(b, i)
                if (a > area) { area = a; best = i }
            }
            i++
        }
        return if (best < 0) null else sampled(b, best, max)
    }
}
