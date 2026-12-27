package com.crowncheats.app.core

import kotlinx.coroutines.delay

/** Turns decisions in capture-frame coordinates into real touch gestures. */
class ActionController(private val stats: StatisticsManager, private val logger: ActivityLogger) {
    @Volatile private var capture: ScreenCaptureManager? = null
    private var lastAt = 0L

    fun bind(c: ScreenCaptureManager?) { capture = c }

    private suspend fun throttle() {
        val wait = 250 - (System.currentTimeMillis() - lastAt)
        if (wait > 0) delay(wait)
        lastAt = System.currentTimeMillis()
    }

    suspend fun tap(x: Int, y: Int): Boolean {
        val c = capture ?: return false
        throttle()
        val ok = AccessibilityManager.gesture(sx(c, x), sy(c, y), sx(c, x), sy(c, y), 60)
        if (ok) stats.action() else logger.log("Tap at ($x,$y) failed", "WARN")
        return ok
    }

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int): Boolean {
        val c = capture ?: return false
        throttle()
        val ok = AccessibilityManager.gesture(sx(c, x1), sy(c, y1), sx(c, x2), sy(c, y2), 250)
        if (ok) stats.action() else logger.log("Swipe failed", "WARN")
        return ok
    }

    private fun sx(c: ScreenCaptureManager, x: Int) = x.toFloat() * c.screenW / c.captureW
    private fun sy(c: ScreenCaptureManager, y: Int) = y.toFloat() * c.screenH / c.captureH
}
