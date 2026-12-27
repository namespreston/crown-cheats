package com.crowncheats.app.core

import android.graphics.Bitmap

/** Axis-aligned box in capture-frame pixels. */
data class Box(val l: Int, val t: Int, val r: Int, val b: Int) {
    val w get() = r - l
    val h get() = b - t
    val cx get() = (l + r) / 2
    val cy get() = (t + b) / 2
    fun overlaps(o: Box, pad: Int = 0) =
        l - pad < o.r && r + pad > o.l && t - pad < o.b && b + pad > o.t
}

data class TextBlock(val text: String, val box: Box)

data class DetectedObject(val label: String, val box: Box, val score: Float)

data class Target(val box: Box, val label: String, val confidence: Float)

enum class ScreenState(val label: String) {
    NOT_ACTIVE("Game not in foreground"),
    LOADING("Loading"),
    MENU("Menu"),
    GAMEPLAY("Active gameplay"),
    PAUSED("Paused"),
    VICTORY("Victory"),
    GAME_OVER("Game over"),
    AD("Advertisement"),
    UNKNOWN("Unknown screen"),
}

enum class AdPhase(val label: String) {
    NONE("No ad"),
    COUNTDOWN("Ad playing - waiting for countdown"),
    WAITING("Ad detected - no safe close button, waiting"),
    DISMISSABLE("Ad dismissible - close button found"),
}

data class AdResult(
    val phase: AdPhase = AdPhase.NONE,
    val target: Target? = null,
    val countdown: String? = null,
    val reason: String = "",
    val candidates: Int = 0,
) {
    val isAd get() = phase != AdPhase.NONE
}

data class Perception(
    val frame: Bitmap,
    val texts: List<TextBlock>,
    val objects: List<DetectedObject>,
    val glyphs: List<Target>,
    val motion: Float,
    val screen: ScreenState,
    val screenConfidence: Float,
    val ad: AdResult,
    val promos: List<Box> = emptyList(),
    val variables: Map<String, String>,
)
