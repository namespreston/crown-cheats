package com.crowncheats.app.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.imgproc.Imgproc
import java.io.File

/** Where a reference image was found. (x, y) is the centre in screenshot pixels. */
data class TemplateMatch(val name: String, val x: Int, val y: Int, val w: Int, val h: Int, val confidence: Float, val found: Boolean)

/** User-supplied reference images, stored privately. Nothing is bundled: references are never invented. */
class ReferenceStore(ctx: Context) {
    private val resolver = ctx.contentResolver
    val dir = File(ctx.filesDir, "references").apply { mkdirs() }

    fun list(): List<File> = dir.listFiles { f -> f.isFile && f.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp") }
        ?.sortedBy { it.name }.orEmpty()

    fun import(uri: Uri, name: String): Boolean = try {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "reference" }
        val target = File(dir, if (safe.contains('.')) safe else "$safe.png")
        resolver.openInputStream(uri)?.use { i -> target.outputStream().use { o -> i.copyTo(o) } } ?: false
        // reject files that are not images
        val ok = BitmapFactory.Options().also { it.inJustDecodeBounds = true; BitmapFactory.decodeFile(target.path, it) }.outWidth > 0
        if (!ok) target.delete()
        ok
    } catch (e: Exception) {
        false
    }

    fun delete(f: File) = f.delete()
}

/** OpenCV normalised cross-correlation template matching of reference images against screenshots. */
class TemplateMatcher(private val store: ReferenceStore) {
    private class Ref(val name: String, val modified: Long, val gray: Mat)

    private var refs: List<Ref> = emptyList()

    fun referenceCount() = store.list().size

    private fun reload() {
        val files = store.list()
        val keep = HashMap<String, Ref>()
        refs.forEach { keep[it.name] = it }
        val next = ArrayList<Ref>()
        for (f in files) {
            val old = keep.remove(f.name)
            if (old != null && old.modified == f.lastModified()) { next.add(old); continue }
            old?.gray?.release()
            val bmp = BitmapFactory.decodeFile(f.path) ?: continue
            next.add(Ref(f.name, f.lastModified(), toGray(bmp)))
            bmp.recycle()
        }
        keep.values.forEach { it.gray.release() }
        refs = next
    }

    private fun toGray(bmp: Bitmap): Mat {
        val rgba = Mat()
        Utils.bitmapToMat(bmp, rgba)
        val g = Mat()
        Imgproc.cvtColor(rgba, g, Imgproc.COLOR_RGBA2GRAY)
        rgba.release()
        return g
    }

    /** Matches every stored reference. Returns an empty list (and does no image work) when there are none. */
    @Synchronized
    fun matchAll(screenshot: Bitmap, threshold: Float): List<TemplateMatch> {
        reload()
        if (refs.isEmpty()) return emptyList()
        val frame = toGray(screenshot)
        try {
            return refs.map { matchGray(frame, it.gray, it.name, threshold) }
        } finally {
            frame.release()
        }
    }

    /** Matches an arbitrary template bitmap (used by the diagnostics self-test). */
    fun matchOne(screenshot: Bitmap, template: Bitmap, name: String, threshold: Float): TemplateMatch {
        val f = toGray(screenshot)
        val t = toGray(template)
        try {
            return matchGray(f, t, name, threshold)
        } finally {
            f.release(); t.release()
        }
    }

    private fun matchGray(frame: Mat, tpl: Mat, name: String, threshold: Float): TemplateMatch {
        if (tpl.cols() > frame.cols() || tpl.rows() > frame.rows()) {
            return TemplateMatch(name, 0, 0, tpl.cols(), tpl.rows(), 0f, false)
        }
        val mean = MatOfDouble(); val std = MatOfDouble()
        Core.meanStdDev(tpl, mean, std)
        val flat = std.toArray().firstOrNull()?.let { it < 2.0 } ?: true // normalised correlation is meaningless on flat images
        mean.release(); std.release()
        if (flat) return TemplateMatch(name, 0, 0, tpl.cols(), tpl.rows(), 0f, false)
        val res = Mat()
        Imgproc.matchTemplate(frame, tpl, res, Imgproc.TM_CCOEFF_NORMED)
        val mm = Core.minMaxLoc(res)
        res.release()
        val conf = if (mm.maxVal.isNaN()) 0f else mm.maxVal.toFloat().coerceIn(0f, 1f)
        return TemplateMatch(
            name, (mm.maxLoc.x + tpl.cols() / 2).toInt(), (mm.maxLoc.y + tpl.rows() / 2).toInt(),
            tpl.cols(), tpl.rows(), conf, conf >= threshold,
        )
    }

    @Synchronized
    fun release() {
        refs.forEach { it.gray.release() }
        refs = emptyList()
    }
}
