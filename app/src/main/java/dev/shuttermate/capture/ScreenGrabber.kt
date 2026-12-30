package dev.shuttermate.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.view.WindowManager

/**
 * Mirrors the screen at half resolution into an ImageReader, always holding on to the newest frame.
 * [capture] turns that frame into a Bitmap on demand.
 */
class ScreenGrabber(
    context: Context,
    private val projection: MediaProjection,
    private val onStopped: () -> Unit,
) {
    private val thread = HandlerThread("ScreenGrabber").apply { start() }
    private val handler = Handler(thread.looper)
    private val bounds = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
    private val densityDpi = context.resources.configuration.densityDpi

    /** Capture size relative to the screen; the pill's screen rect is scaled by this to mask it. */
    val scale = 0.5f
    private val width = (bounds.width() * scale).toInt()
    private val height = (bounds.height() * scale).toInt()

    private val lock = Any()
    private var latest: Image? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null

    fun start() {
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = onStopped()
        }, handler)

        val r = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ reader ->
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            synchronized(lock) {
                latest?.close()
                latest = image
            }
        }, handler)
        reader = r
        display = projection.createVirtualDisplay(
            "ShutterMate", width, height, (densityDpi * scale).toInt(),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
    }

    /** The newest screen frame as a mutable Bitmap, or null before the first frame arrives. */
    fun capture(): Bitmap? = synchronized(lock) {
        val image = latest ?: return null
        val plane = image.planes[0]
        val rowPixels = plane.rowStride / plane.pixelStride
        val padded = Bitmap.createBitmap(rowPixels, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer.rewind())
        if (rowPixels == width) return padded
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { out ->
            Canvas(out).drawBitmap(padded, 0f, 0f, null)
            padded.recycle()
        }
    }

    fun stop() {
        display?.release()
        display = null
        synchronized(lock) {
            latest?.close()
            latest = null
        }
        reader?.close()
        reader = null
        runCatching { projection.stop() }
        thread.quitSafely()
    }
}
