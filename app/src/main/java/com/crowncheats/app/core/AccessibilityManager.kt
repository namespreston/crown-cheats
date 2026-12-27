package com.crowncheats.app.core

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

    fun back(): Boolean = service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: false

    /** Brings the selected game back to the foreground (used after an ad sent the user to the store). */
    fun launchGame(pkg: String): Boolean {
        val s = service ?: return false
        val i = s.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try { s.startActivity(i); true } catch (e: Exception) { false }
    }

    class NodeInfo(val text: String, val id: String, val rect: Rect, val clickable: Boolean)

    /** Package of the window the user is really looking at (more reliable than window events alone). */
    fun activePackage(): String? {
        val p = service?.rootInActiveWindow?.packageName?.toString() ?: return null
        return if (p == "com.android.systemui" || p.contains("inputmethod")) null else p
    }

    /** Visible accessibility nodes with text, description or view id (bounded traversal). */
    fun nodes(): List<NodeInfo> {
        val root = service?.rootInActiveWindow ?: return emptyList()
        val out = ArrayList<NodeInfo>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 400) {
            val n = stack.removeLast()
            visited++
            val text = (n.text ?: n.contentDescription)?.toString().orEmpty()
            val id = n.viewIdResourceName.orEmpty()
            if ((text.isNotBlank() || id.isNotBlank()) && n.isVisibleToUser) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) out.add(NodeInfo(text, id, r, n.isClickable))
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.addLast(it) }
        }
        return out
    }

    /** Shows/hides the transparent teach overlay. [onTap] gets real screen pixel coordinates of each user tap. */
    fun setTeachOverlay(on: Boolean, onTap: ((Float, Float) -> Unit)? = null) {
        val s = service ?: return
        Handler(Looper.getMainLooper()).post { if (on) s.showTeach(onTap) else s.hideTeach() }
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

    private var overlay: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun setTouchable(touchable: Boolean) {
        val v = overlay ?: return
        val p = overlayParams ?: return
        p.flags = if (touchable) p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(v, p)
    }

    /**
     * Full-screen, invisible overlay: it sees where the user touches, then replays the touch
     * to the game underneath, so the user plays normally while Crown Cheats watches.
     */
    internal fun showTeach(onTap: ((Float, Float) -> Unit)?) {
        if (overlay != null) return
        val view = object : View(this) {
            private var dx = 0f
            private var dy = 0f
            private var t0 = 0L
            override fun onTouchEvent(e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; t0 = e.eventTime }
                    MotionEvent.ACTION_UP -> {
                        val ux = e.rawX
                        val uy = e.rawY
                        val dur = (e.eventTime - t0).coerceIn(30, 1500)
                        val isTap = Math.hypot((ux - dx).toDouble(), (uy - dy).toDouble()) < 40
                        uiScope.launch {
                            setTouchable(false)
                            AccessibilityManager.gesture(dx, dy, if (isTap) dx else ux, if (isTap) dy else uy, if (isTap) 50 else dur)
                            delay(120)
                            setTouchable(true)
                        }
                        if (isTap) onTap?.invoke(dx, dy)
                    }
                }
                return true
            }
        }
        view.setBackgroundColor(0x01000000)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        overlay = view
        overlayParams = lp
        (getSystemService(WINDOW_SERVICE) as WindowManager).addView(view, lp)
    }

    internal fun hideTeach() {
        val v = overlay ?: return
        overlay = null
        try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {}
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        hideTeach()
        AccessibilityManager.attach(null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityManager.attach(null)
        super.onDestroy()
    }
}
