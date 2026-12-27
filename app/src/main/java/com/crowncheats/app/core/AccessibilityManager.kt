package com.crowncheats.app.core

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** Bridge between the system-bound accessibility service and the rest of the app. */
object AccessibilityManager {
    @Volatile private var service: CrownAccessibilityService? = null

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled

    @Volatile var foregroundPackage: String = ""
        private set
    @Volatile var foregroundClass: String = ""
        private set

    internal fun attach(s: CrownAccessibilityService?) {
        service = s
        _enabled.value = s != null
    }

    internal fun onWindowChanged(pkg: String, cls: String) {
        foregroundPackage = pkg
        foregroundClass = cls
    }

    /** Performs a tap/swipe in real screen pixels. Returns true if the gesture completed. */
    suspend fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val s = service ?: return false
        val path = Path().apply {
            moveTo(x1, y1)
            if (x1 != x2 || y1 != y2) lineTo(x2, y2)
        }
        val done = CompletableDeferred<Boolean>()
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceAtLeast(1)))
            .build()
        val ok = s.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { done.complete(true) }
            override fun onCancelled(d: GestureDescription?) { done.complete(false) }
        }, null)
        if (!ok) return false
        return withTimeoutOrNull(durationMs + 2000) { done.await() } ?: false
    }
}

class CrownAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityManager.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == "com.android.systemui" || pkg.contains("inputmethod")) return
        AccessibilityManager.onWindowChanged(pkg, event.className?.toString() ?: "")
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        AccessibilityManager.attach(null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityManager.attach(null)
        super.onDestroy()
    }
}
