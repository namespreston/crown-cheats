package com.crowncheats.app.core

import android.graphics.Bitmap

/** Detects interactive game objects in a frame. */
class ObjectDetectionEngine(private val image: ImageProcessor) {
    fun detect(frame: Bitmap): List<DetectedObject> = image.salientBlobs(frame)
}
