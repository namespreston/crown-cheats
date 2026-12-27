package com.crowncheats.app.core

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What the helix tower looks like right now, measured from the actual screenshot. */
class HelixView(
    val ballX: Int,
    val ballD: Int,
    val ballFound: Boolean,
    val towerL: Int,
    val towerR: Int,
    val platformFound: Boolean,
    val platformTop: Int,
    val cls: IntArray, // per x: OUT / GAP / SAFE / BLACK for the platform nearest below the ball
)

/**
 * Closed-loop player for helix-tower ball games (Crown Crush: Helix Ball Jump).
 * Per frame it locates the ball, measures the tower width from the screenshot, finds the platform
 * under the ball and classifies each column of it as gap / safe colour / black hazard, then rotates
 * the tower (drag or tap) so the ball lands on a gap or safe section and never on black.
 * Rotation direction and strength are adapted from whether previous moves reduced the danger.
 */
class HelixPlayer(private val image: ImageProcessor) {
    companion object {
        const val OUT = 0
        const val GAP = 1
        const val SAFE = 2
        const val BLACK = 3
    }

    private var sign = 1
    private var gain = 1.0f
    private var lastDx = 0
    private var lastCost = -1f
    private var badStreak = 0

    fun reset() {
        sign = 1; gain = 1f; lastDx = 0; lastCost = -1f; badStreak = 0
    }

    fun analyze(bmp: Bitmap): HelixView {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val ball = image.findBall(bmp)
        val d = ball?.let { max(it.w, it.h) } ?: (w * 0.09f).toInt()
        val by = ball?.b ?: (h * 0.35f).toInt()
        val edge = max(2, (w * 0.04f).toInt())

        fun bg(y: Int): IntArray {
            var r = 0; var g = 0; var b = 0; var n = 0
            for (x in 0 until edge) for (xx in intArrayOf(x, w - 1 - x)) {
                val c = px[y * w + xx]
                r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255; n++
            }
            return intArrayOf(r / n, g / n, b / n)
        }

        fun kind(x: Int, y: Int, bg: IntArray): Int {
            val c = px[y * w + x]
            val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
            if (abs(r - bg[0]) + abs(g - bg[1]) + abs(b - bg[2]) < 45) return GAP
            if (max(r, max(g, b)) < 55) return BLACK
            return SAFE
        }

        val bandEnd = min(h - 2, by + (h * 0.45f).toInt())
        val bgRows = HashMap<Int, IntArray>()
        fun bgRow(y: Int) = bgRows.getOrPut(y) { bg(y) }

        // Tower extents: columns that are non-background in a good share of rows below the ball.
        val colCount = IntArray(w)
        var rows = 0
        var y = by + 2
        while (y < bandEnd) {
            val b = bgRow(y)
            for (x in 0 until w) if (kind(x, y, b) != GAP) colCount[x]++
            rows++
            y += 6
        }
        var l = 0
        var r = w - 1
        if (rows > 0) {
            while (l < w && colCount[l] < rows * 0.12) l++
            while (r > l && colCount[r] < rows * 0.12) r--
        }
        if (r - l < w * 0.2) { l = (w * 0.15f).toInt(); r = (w * 0.85f).toInt() }

        // First row below the ball where a platform spans the tower.
        var platTop = -1
        y = by + 2
        while (y < bandEnd) {
            val b = bgRow(y)
            var non = 0; var tot = 0
            var x = l
            while (x <= r) { if (kind(x, y, b) != GAP) non++; tot++; x += 3 }
            if (tot > 0 && non > tot * 0.3) { platTop = y; break }
            y += 2
        }

        val cls = IntArray(w) { OUT }
        if (platTop >= 0) {
            val bottom = min(h - 1, platTop + max(6, d / 2))
            for (x in l..r) {
                var gap = 0; var safe = 0; var black = 0
                var yy = platTop
                while (yy <= bottom) {
                    when (kind(x, yy, bgRow(yy))) { GAP -> gap++; SAFE -> safe++; else -> black++ }
                    yy += 2
                }
                cls[x] = when {
                    black >= safe && black >= gap -> BLACK
                    gap >= safe -> GAP
                    else -> SAFE
                }
            }
        }
        val bx = ball?.cx?.takeIf { abs(it - (l + r) / 2) < w * 0.12 } ?: ((l + r) / 2)
        return HelixView(bx, d, ball != null, l, r, platTop >= 0, platTop, cls)
    }

    fun decide(p: Perception, tapMode: Boolean): Decision {
        val w = p.frame.width
        val h = p.frame.height
        val v = analyze(p.frame)
        if (!v.platformFound) {
            lastDx = 0
            return Decision(ActionKind.WAIT, objective = "Ball is falling - no platform to adjust for", confidence = 0.6f)
        }
        val half = max(6, (v.ballD * 0.75f).toInt())
        fun colCost(x: Int): Float {
            if (x < v.towerL || x > v.towerR) return 5f
            return when (v.cls[x]) { BLACK -> 10f; SAFE -> 0.2f; GAP -> 0f; else -> 5f }
        }
        fun cost(center: Int): Float {
            var c = 0f
            for (x in center - half..center + half) c += colCost(x)
            return c / (2 * half + 1)
        }

        val c0 = cost(v.ballX)

        // Did our previous move help? If not twice in a row, the rotation direction is probably reversed.
        if (lastDx != 0 && lastCost >= 0f) {
            if (c0 >= lastCost - 0.3f) {
                badStreak++
                if (badStreak >= 2) { sign = -sign; badStreak = 0 }
            } else badStreak = 0
        }
        lastDx = 0

        if (c0 < 1f) {
            lastCost = -1f
            return Decision(ActionKind.WAIT, objective = "Landing zone is safe - holding", confidence = 0.9f)
        }

        var bestDx = 0
        var bestCost = c0
        val maxShift = (v.towerR - v.towerL) / 2
        var dx = -maxShift
        while (dx <= maxShift) {
            val cc = cost(v.ballX - dx) + 0.002f * abs(dx)
            if (cc < bestCost - 0.05f) { bestCost = cc; bestDx = dx }
            dx += 3
        }
        if (bestDx == 0) {
            lastCost = -1f
            return Decision(ActionKind.WAIT, objective = "No safer section visible yet", confidence = 0.4f)
        }

        lastDx = bestDx
        lastCost = c0
        val conf = (1f - bestCost / c0).coerceIn(0.2f, 0.95f)
        val amount = (bestDx * gain * sign).coerceIn(-w * 0.4f, w * 0.4f)
        val y0 = (h * 0.82f).toInt()
        val danger = if (v.cls[v.ballX.coerceIn(0, w - 1)] == BLACK) "black hazard" else "hazard edge"
        return if (tapMode) {
            val right = bestDx * sign > 0
            val x = if (right) (w * 0.8f).toInt() else (w * 0.2f).toInt()
            Decision(ActionKind.TAP, x, y0, objective = "Avoid $danger: tap ${if (right) "right" else "left"}", confidence = conf, label = "tap")
        } else {
            val cx = w / 2
            val x1 = (cx - amount / 2).toInt()
            val x2 = (cx + amount / 2).toInt()
            Decision(ActionKind.SWIPE, x1, y0, x2, y0, "Avoid $danger: rotate tower ${if (amount > 0) "right" else "left"} ${abs(amount).toInt()}px", conf, label = "rotate")
        }
    }
}
