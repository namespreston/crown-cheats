package com.crowncheats.app.core

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Fuses OCR, OpenCV and classification into a single [Perception] per frame. */
class GamePerceptionEngine(
    private val image: ImageProcessor,
    private val ocr: OCRProcessor,
    private val objects: ObjectDetectionEngine,
    private val ads: AdvertisementDetector,
    private val detector: GameDetector,
    private val learner: AdCloseLearner,
) {
    private val scoreRx = Regex("^[\\d,.]{1,10}$")
    private val levelRx = Regex("(?i)level\\s*(\\d+)")
    private val progressRx = Regex("(\\d{1,3})\\s*%")

    private var cachedTexts: List<TextBlock> = emptyList()
    private var cachedGlyphs: List<Target> = emptyList()
    private var cachedPromos: List<Box> = emptyList()
    private var cachedLearned: List<Target> = emptyList()
    private var cachedAt = 0L
    private var lastScreen = ScreenState.UNKNOWN

    /**
     * @param fast  during active gameplay of a fast game, reuse OCR/glyph results for up to 700 ms so frames
     *              can be analysed ~8x per second.
     * @param extraTexts / nodeTargets  text and close-like controls from the accessibility tree.
     * @param adContext  the user just returned from an ad's external page: treat the screen as ad context.
     */
    suspend fun perceive(
        frame: Bitmap,
        prev: Bitmap?,
        foregroundIsGame: Boolean,
        foregroundClass: String,
        foreignActivity: Boolean = false,
        extraTexts: List<TextBlock> = emptyList(),
        nodeTargets: List<Target> = emptyList(),
        adContext: Boolean = false,
        fast: Boolean = false,
    ): Perception = withContext(Dispatchers.Default) {
        val now = System.currentTimeMillis()
        val motion = image.motion(prev, frame)
        val reuse = fast && lastScreen == ScreenState.GAMEPLAY && now - cachedAt < 700 && !adContext
        if (!reuse) {
            cachedTexts = ocr.read(frame) + extraTexts
            cachedGlyphs = image.findCloseGlyphs(frame)
            cachedLearned = if (foregroundIsGame) learner.match(frame) else emptyList()
            cachedPromos = image.findPromoButtons(frame)
            cachedAt = now
        }
        val texts = cachedTexts
        val glyphs = cachedGlyphs
        ads.learnedClasses = learner.learnedClasses
        val ad = if (foregroundIsGame) {
            ads.analyze(texts, glyphs, foregroundClass, frame.width, frame.height, cachedLearned, foreignActivity, nodeTargets, adContext, cachedPromos)
        } else AdResult()
        val (screen, conf) = detector.classify(foregroundIsGame, ad, texts, motion, image.brightnessStats(frame))
        lastScreen = screen
        val objs = if (screen == ScreenState.GAMEPLAY && !fast) objects.detect(frame) else emptyList()
        Perception(frame, texts, objs, glyphs, motion, screen, conf, ad, cachedPromos, variables(texts, frame.height))
    }

    private fun variables(texts: List<TextBlock>, frameH: Int): Map<String, String> {
        val v = LinkedHashMap<String, String>()
        texts.firstNotNullOfOrNull { levelRx.find(it.text)?.groupValues?.get(1) }?.let { v["level"] = it }
        texts.firstNotNullOfOrNull { progressRx.find(it.text)?.groupValues?.get(1) }?.let { v["progress"] = "$it%" }
        texts.filter { it.box.cy < frameH * 0.25 && scoreRx.matches(it.text.replace(" ", "")) }
            .maxByOrNull { it.box.h }?.let { v["score"] = it.text.replace(" ", "") }
        return v
    }
}
