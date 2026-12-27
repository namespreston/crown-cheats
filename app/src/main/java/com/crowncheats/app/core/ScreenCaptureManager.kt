package com.crowncheats.app.core

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager

/** MediaProjection screen capture, downscaled so vision/OCR stays fast. */
class ScreenCaptureManager(private val ctx: Context, private val projection: MediaProjection) : FrameSource {
    override val screenW: Int
    override val screenH: Int
    override val captureW: Int
    override val captureH: Int
    private val dpi: Int
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var stopped = false
    var onStopped: (() -> Unit)? = null

    init {
        val m = DisplayMetrics()
        @Suppress("DEPRECATION")
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
        screenW = m.widthPixels
        screenH = m.heightPixels
        dpi = m.densityDpi
        val scale = 1000f / maxOf(screenW, screenH)
        captureW = (screenW * scale).toInt() and 1.inv()
        captureH = (screenH * scale).toInt() and 1.inv()
    }

    @SuppressLint("WrongConstant")
    fun start() {
        val handler = Handler(Looper.getMainLooper())
        // Required on Android 14+: callback must be registered before creating the display.
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (!stopped) onStopped?.invoke()
            }
        }, handler)
        val r = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 2)
        reader = r
        display = projection.createVirtualDisplay(
            "CrownCheats", captureW, captureH, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
    }

    /** Latest frame as an independent bitmap, or null if none is available yet. */
    override fun latest(): Bitmap? {
        val img = reader?.acquireLatestImage() ?: return null
        try {
            val plane = img.planes[0]
            val pixelStride = plane.pixelStride
            val rowPadding = plane.rowStride - pixelStride * captureW
            val wide = Bitmap.createBitmap(captureW + rowPadding / pixelStride, captureH, Bitmap.Config.ARGB_8888)
            wide.copyPixelsFromBuffer(plane.buffer)
            if (wide.width == captureW) return wide
            val cropped = Bitmap.createBitmap(wide, 0, 0, captureW, captureH)
            wide.recycle()
            return cropped
        } finally {
            img.close()
        }
    }

    override fun release() {
        stopped = true
        display?.release(); display = null
        reader?.close(); reader = null
        projection.stop()
    }
}
