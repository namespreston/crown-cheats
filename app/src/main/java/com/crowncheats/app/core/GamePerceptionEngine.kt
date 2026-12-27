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

    suspend fun perceive(frame: Bitmap, prev: Bitmap?, foregroundIsGame: Boolean, foregroundClass: String, foreignActivity: Boolean = false): Perception =
        withContext(Dispatchers.Default) {
            val texts = ocr.read(frame)
            val motion = image.motion(prev, frame)
            val glyphs = image.findCloseGlyphs(frame)
            val learned = if (foregroundIsGame) learner.match(frame) else emptyList()
            ads.learnedClasses = learner.learnedClasses
            val ad = if (foregroundIsGame) ads.analyze(texts, glyphs, foregroundClass, frame.width, frame.height, learned, foreignActivity) else AdResult()
            val (screen, conf) = detector.classify(foregroundIsGame, ad, texts, motion, image.brightnessStats(frame))
            val objs = if (screen == ScreenState.GAMEPLAY) objects.detect(frame) else emptyList()
            Perception(frame, texts, objs, glyphs, motion, screen, conf, ad, variables(texts, frame.height))
        }

    private fun variables(texts: List<TextBlock>, frameH: Int): Map<String, String> {
        val v = LinkedHashMap<String, String>()
        texts.firstNotNullOfOrNull { levelRx.find(it.text)?.groupValues?.get(1) }?.let { v["level"] = it }
        texts.filter { it.box.cy < frameH * 0.25 && scoreRx.matches(it.text.replace(" ", "")) }
            .maxByOrNull { it.box.h }?.let { v["score"] = it.text.replace(" ", "") }
        return v
    }
}
