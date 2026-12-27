package com.crowncheats.app.core

import kotlin.math.abs

/**
 * Detects advertisements and *legitimate* dismissal controls.
 *
 * Safety rules enforced here:
 *  - a close control is only offered when there is independent evidence an ad is showing;
 *  - nothing is offered while a countdown / reward timer is visible (no bypassing);
 *  - install / download / "learn more" style controls are never candidates, and candidates
 *    overlapping such text are rejected;
 *  - a candidate must be seen at (nearly) the same spot in two consecutive frames and have
 *    confidence >= MIN_CONFIDENCE, otherwise the detector reports WAITING.
 */
class AdvertisementDetector {
    companion object {
        const val MIN_CONFIDENCE = 0.75f

        private val CLOSE_WORDS = setOf("close", "closead", "closeads", "done", "dismiss")
        private val SKIP_AD_WORDS = setOf("skipad", "skipads", "skipvideo")
        private val SKIP_WORDS = setOf("skip")
        private val X_GLYPHS = setOf("x", "×", "✕", "✖", "✗", "╳", "⨯")

        private val AD_CLASS_MARKERS = listOf(
            "adactivity", ".ads.", "adunit", "applovin", "ironsource", "vungle", "unity3d.ads",
            "chartboost", "mbridge", "inmobi", "admob", "interstitial", "rewardedvideo", "fullscreenad",
        )
        private val AD_TEXT = listOf(
            Regex("advert"), Regex("^ads?$"), Regex("^ad\\b"), Regex("\\bad\\s*\\d"), Regex("sponsored"),
            Regex("learn more"), Regex("^install"), Regex("install now"), Regex("ad by"),
        )
        private val COUNTDOWN = listOf(
            Regex("\\b(reward(ed)?|skip|close|ad|video)\\s*(in|ends in|:)\\s*\\d{1,2}\\s*s?\\b"),
            Regex("^\\d{1,2}\\s*s?$"),
            Regex("^\\d{1,2}:\\d{2}$"),
        )
        private val DANGEROUS = listOf(
            "install", "download", "play", "open", "learn", "more", "get", "shop", "buy", "now",
            "free", "claim", "watch", "visit", "sign", "subscribe", "update",
        )
    }

    @Volatile var learnedClasses: Set<String> = emptySet()

    private var lastCandidate: Box? = null
    private var stableCount = 0

    fun reset() {
        lastCandidate = null
        stableCount = 0
    }

    fun analyze(
        texts: List<TextBlock>,
        glyphs: List<Target>,
        foregroundClass: String,
        frameW: Int,
        frameH: Int,
        learned: List<Target> = emptyList(),
        foreignActivity: Boolean = false,
        nodeTargets: List<Target> = emptyList(),
        adContext: Boolean = false,
        promos: List<Box> = emptyList(),
    ): AdResult {
        val cls = foregroundClass.lowercase()
        val classEvidence = AD_CLASS_MARKERS.any { cls.contains(it) } || foregroundClass in learnedClasses
        val reasons = ArrayList<String>()
        if (classEvidence) reasons.add("ad activity")
        if (learned.isNotEmpty()) reasons.add("taught close button")
        if (promos.isNotEmpty()) reasons.add("promo button")
        if (adContext) reasons.add("returned to the game after an ad")

        var textEvidence = false
        var countdown: String? = null // explicit "reward in 5" / "skip in 5" style timer
        var bareTimer: String? = null // lone number in a corner: only blocks dismissal, is not ad evidence
        val candidates = ArrayList<Target>()

        fun inCorner(b: Box) =
            (b.cx < frameW * 0.28 || b.cx > frameW * 0.72) && (b.cy < frameH * 0.16 || b.cy > frameH * 0.84)

        for (t in texts) {
            val raw = t.text.trim()
            val low = raw.lowercase()
            val letters = low.filter { it.isLetter() }
            if (AD_TEXT.any { it.containsMatchIn(low) }) { textEvidence = true; reasons.add("text '$raw'") }
            if (COUNTDOWN[0].containsMatchIn(low)) { countdown = raw; continue }
            if (COUNTDOWN.drop(1).any { it.containsMatchIn(low) } && inCorner(t.box)) { bareTimer = raw; continue }
            when {
                letters in SKIP_AD_WORDS && raw.none { it.isDigit() } -> {
                    textEvidence = true; reasons.add("skip control")
                    candidates.add(Target(t.box, raw, 0.9f))
                }
                (letters in SKIP_WORDS || letters in CLOSE_WORDS) && raw.none { it.isDigit() } ->
                    candidates.add(Target(t.box, raw, 0.85f))
                low in X_GLYPHS && t.box.w < frameW * 0.12 && inCorner(t.box) ->
                    candidates.add(Target(t.box, "X", 0.8f))
            }
        }
        glyphs.forEach { candidates.add(it) }
        learned.forEach { candidates.add(it) }
        nodeTargets.forEach { candidates.add(it) }

        val explicitSkip = candidates.any { it.label.lowercase().filter(Char::isLetter) in SKIP_AD_WORDS }
        // An activity that is not the game's main one, together with a close-like control, is an ad.
        val foreignEvidence = foreignActivity && candidates.isNotEmpty()
        if (foreignEvidence) reasons.add("different activity than gameplay")
        val evidence = classEvidence || textEvidence || countdown != null || explicitSkip || learned.isNotEmpty() || foreignEvidence || adContext || promos.isNotEmpty()
        if (!evidence) {
            reset()
            return AdResult()
        }

        val timer = countdown ?: bareTimer
        if (timer != null) {
            reset()
            return AdResult(AdPhase.COUNTDOWN, null, timer, "countdown '$timer' visible: " + reasons.distinct().joinToString(), candidates.size)
        }

        val unsafe = texts.filter { t -> DANGEROUS.any { t.text.lowercase().contains(it) } }
        val best = candidates
            .filter { c -> c.confidence >= MIN_CONFIDENCE && unsafe.none { it.box.overlaps(c.box, 6) } && promos.none { it.overlaps(c.box, 6) } }
            .maxByOrNull { it.confidence }

        if (best == null) {
            reset()
            return AdResult(AdPhase.WAITING, null, null, "no safe close control: " + reasons.distinct().joinToString(), candidates.size)
        }

        val prev = lastCandidate
        if (prev != null && abs(prev.cx - best.box.cx) <= 14 && abs(prev.cy - best.box.cy) <= 14) stableCount++ else stableCount = 1
        lastCandidate = best.box
        return if (stableCount >= 2) {
            AdResult(AdPhase.DISMISSABLE, best, null, "'${best.label}' confirmed in ${stableCount} frames", candidates.size)
        } else {
            AdResult(AdPhase.WAITING, null, null, "confirming '${best.label}' position", candidates.size)
        }
    }
}
