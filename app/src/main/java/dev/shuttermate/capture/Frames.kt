package dev.shuttermate.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream

object Frames {
    /** Downscale so the long side is at most [maxSide] and encode as JPEG for the model. */
    fun jpeg(src: Bitmap, maxSide: Int = 768, quality: Int = 85): ByteArray {
        val longSide = maxOf(src.width, src.height)
        val scaled = if (longSide > maxSide) {
            val f = maxSide.toFloat() / longSide
            src.scale((src.width * f).toInt(), (src.height * f).toInt(), filter = true)
        } else src
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== src) scaled.recycle()
        return out.toByteArray()
    }

    /** Paint our own pill out of the frame (only matters in full-screen capture). */
    fun mask(bitmap: Bitmap, rect: Rect?) {
        if (rect == null || rect.isEmpty) return
        Canvas(bitmap).drawRect(rect, Paint().apply { color = Color.BLACK })
    }
}
