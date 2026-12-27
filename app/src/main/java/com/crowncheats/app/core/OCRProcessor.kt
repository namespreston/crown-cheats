package com.crowncheats.app.core

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await

/** On-device OCR via Google ML Kit. */
class OCRProcessor {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun read(bmp: Bitmap): List<TextBlock> {
        val result = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()
        val out = ArrayList<TextBlock>()
        for (block in result.textBlocks) for (line in block.lines) {
            val b = line.boundingBox ?: continue
            if (line.text.isNotBlank()) out.add(TextBlock(line.text.trim(), Box(b.left, b.top, b.right, b.bottom)))
        }
        return out
    }

    fun close() = recognizer.close()
}
