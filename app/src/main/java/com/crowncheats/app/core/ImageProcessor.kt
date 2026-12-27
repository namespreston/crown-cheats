package com.crowncheats.app.core

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** OpenCV based low level vision primitives. */
class TemplateSpec(val bytes: ByteArray, val size: Int, val offX: Int, val offY: Int, val xFrac: Float, val yFrac: Float)

const val LEARNED_MATCH = 0.82

class ImageProcessor {

    private fun rgba(bmp: Bitmap): Mat {
        val m = Mat()
        Utils.bitmapToMat(bmp, m)
        return m
    }

    private fun smallGray(bmp: Bitmap): Mat {
        val src = rgba(bmp)
        val g = Mat()
        Imgproc.cvtColor(src, g, Imgproc.COLOR_RGBA2GRAY)
        val s = Mat()
        Imgproc.resize(g, s, Size(108.0, 108.0 * bmp.height / bmp.width))
        src.release(); g.release()
        return s
    }

    /** Fraction (0..1) of pixels that changed noticeably between two frames. */
    fun motion(prev: Bitmap?, cur: Bitmap): Float {
        if (prev == null || prev.width != cur.width || prev.height != cur.height) return 0f
        val a = smallGray(prev)
        val b = smallGray(cur)
        val d = Mat()
        Core.absdiff(a, b, d)
        val t = Mat()
        Imgproc.threshold(d, t, 25.0, 1.0, Imgproc.THRESH_BINARY)
        val v = Core.mean(t).`val`[0].toFloat()
        a.release(); b.release(); d.release(); t.release()
        return v
    }

    /** Returns (mean brightness, std-dev) of the frame in 0..255. */
    fun brightnessStats(bmp: Bitmap): Pair<Float, Float> {
        val g = smallGray(bmp)
        val mean = MatOfDouble()
        val std = MatOfDouble()
        Core.meanStdDev(g, mean, std)
        val r = Pair(mean.toArray()[0].toFloat(), std.toArray()[0].toFloat())
        g.release(); mean.release(); std.release()
        return r
    }

    /**
     * Finds "X" shaped glyphs in the four screen corners: two crossing diagonal strokes
     * found with Canny + probabilistic Hough transform.
     */
    fun findCloseGlyphs(bmp: Bitmap): List<Target> {
        val src = rgba(bmp)
        val gray = Mat()
        Imgproc.cvtColor(src, gray, Imgproc.COLOR_RGBA2GRAY)
        src.release()
        val w = gray.cols()
        val h = gray.rows()
        val zw = (w * 0.28).toInt()
        val zh = (h * 0.14).toInt()
        val zones = listOf(
            Rect(0, 0, zw, zh), Rect(w - zw, 0, zw, zh),
            Rect(0, h - zh, zw, zh), Rect(w - zw, h - zh, zw, zh),
        )
        val out = ArrayList<Target>()
        for (z in zones) {
            val roi = gray.submat(z)
            val blur = Mat()
            Imgproc.GaussianBlur(roi, blur, Size(3.0, 3.0), 0.0)
            val edges = Mat()
            Imgproc.Canny(blur, edges, 40.0, 120.0)
            val lines = Mat()
            Imgproc.HoughLinesP(edges, lines, 1.0, Math.PI / 180, 12, 10.0, 3.0)
            // each: x1,y1,x2,y2,len, slopeSign
            val back = ArrayList<DoubleArray>()
            val fwd = ArrayList<DoubleArray>()
            for (i in 0 until lines.rows()) {
                val l = lines.get(i, 0)
                val dx = l[2] - l[0]
                val dy = l[3] - l[1]
                val len = hypot(dx, dy)
                if (len < 10 || len > 90) continue
                val ang = Math.toDegrees(atan2(dy, dx)).let { if (it < 0) it + 180 else it }
                val seg = doubleArrayOf(l[0], l[1], l[2], l[3], len)
                if (ang in 33.0..57.0) back.add(seg) else if (ang in 123.0..147.0) fwd.add(seg)
            }
            val centers = ArrayList<DoubleArray>() // cx, cy, size
            for (a in back) for (b in fwd) {
                val acx = (a[0] + a[2]) / 2; val acy = (a[1] + a[3]) / 2
                val bcx = (b[0] + b[2]) / 2; val bcy = (b[1] + b[3]) / 2
                val tol = 0.25 * max(a[4], b[4]) + 3
                if (abs(acx - bcx) <= tol && abs(acy - bcy) <= tol && abs(a[4] - b[4]) <= 0.5 * max(a[4], b[4])) {
                    centers.add(doubleArrayOf((acx + bcx) / 2, (acy + bcy) / 2, max(a[4], b[4])))
                }
            }
            val used = BooleanArray(centers.size)
            for (i in centers.indices) {
                if (used[i]) continue
                var n = 0; var sx = 0.0; var sy = 0.0; var ss = 0.0
                for (j in i until centers.size) {
                    if (!used[j] && hypot(centers[i][0] - centers[j][0], centers[i][1] - centers[j][1]) < 10) {
                        used[j] = true; n++; sx += centers[j][0]; sy += centers[j][1]; ss = max(ss, centers[j][2])
                    }
                }
                if (n < 2) continue
                val cx = (sx / n).toInt() + z.x
                val cy = (sy / n).toInt() + z.y
                val half = (ss * 0.6).toInt().coerceAtLeast(8)
                out.add(
                    Target(
                        Box(max(0, cx - half), max(0, cy - half), min(w, cx + half), min(h, cy + half)),
                        "X",
                        min(0.95f, 0.6f + 0.07f * n),
                    )
                )
            }
            roi.release(); blur.release(); edges.release(); lines.release()
        }
        gray.release()
        return out
    }

    /**
     * Wide, solid, saturated rounded rectangles (green/blue/orange) in the lower 60% of the screen:
     * what "Install" / "Play" / "Open" call-to-action buttons of ads and Google Play look like.
     * These are never tapped; they only count as ad evidence and as no-go areas.
     */
    fun findPromoButtons(bmp: Bitmap): List<Box> {
        val src = rgba(bmp)
        val hsv = Mat()
        Imgproc.cvtColor(src, hsv, Imgproc.COLOR_RGB2HSV)
        src.release()
        val mask = Mat()
        Core.inRange(hsv, Scalar(8.0, 150.0, 130.0), Scalar(130.0, 255.0, 255.0), mask)
        hsv.release()
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, k)
        k.release()
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(mask, contours, Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        val w = bmp.width
        val h = bmp.height
        val out = ArrayList<Box>()
        for (c in contours) {
            val r = Imgproc.boundingRect(c)
            val fill = Imgproc.contourArea(c) / (r.width * r.height).toDouble().coerceAtLeast(1.0)
            if (r.width in (w * 0.25).toInt()..(w * 0.9).toInt() && r.height in (h * 0.035).toInt()..(h * 0.13).toInt() &&
                r.width >= r.height * 2.5 && fill > 0.85 && r.y > h * 0.4
            ) out.add(Box(r.x, r.y, r.x + r.width, r.y + r.height))
            c.release()
        }
        mask.release()
        return out
    }

    /** Saturated, compact colour regions - candidates for interactive game objects. */
    fun salientBlobs(bmp: Bitmap, maxCount: Int = 12): List<DetectedObject> {
        val src = rgba(bmp)
        val rgb = Mat()
        Imgproc.cvtColor(src, rgb, Imgproc.COLOR_RGBA2RGB)
        val hsv = Mat()
        Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
        val mask = Mat()
        Core.inRange(hsv, Scalar(0.0, 110.0, 90.0), Scalar(180.0, 255.0, 255.0), mask)
        val k = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(5.0, 5.0))
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, k)
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, k)
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(mask, contours, Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
        val frameArea = bmp.width.toDouble() * bmp.height
        val res = ArrayList<DetectedObject>()
        for (c in contours) {
            val r = Imgproc.boundingRect(c)
            val ra = r.width.toDouble() * r.height
            if (ra < frameArea * 0.0008 || ra > frameArea * 0.25) { c.release(); continue }
            val solidity = (Imgproc.contourArea(c) / ra).toFloat()
            val hue = hsv.get(r.y + r.height / 2, r.x + r.width / 2)?.get(0) ?: 0.0
            res.add(
                DetectedObject(
                    hueName(hue),
                    Box(r.x, r.y, r.x + r.width, r.y + r.height),
                    (solidity * 0.7f + min(1.0, ra / (frameArea * 0.02)).toFloat() * 0.3f).coerceIn(0f, 1f),
                )
            )
            c.release()
        }
        src.release(); rgb.release(); hsv.release(); mask.release(); k.release()
        return res.sortedByDescending { it.score }.take(maxCount)
    }

    private fun grayMat(bmp: Bitmap): Mat {
        val src = rgba(bmp)
        val g = Mat()
        Imgproc.cvtColor(src, g, Imgproc.COLOR_RGBA2GRAY)
        src.release()
        return g
    }

    /** Grayscale crop of [size]x[size] around (cx,cy), shifted to stay inside the frame. Null if too flat to match. */
    fun cropTemplate(bmp: Bitmap, cx: Int, cy: Int, size: Int): TemplateSpec? {
        if (bmp.width < size || bmp.height < size) return null
        val x0 = (cx - size / 2).coerceIn(0, bmp.width - size)
        val y0 = (cy - size / 2).coerceIn(0, bmp.height - size)
        val g = grayMat(bmp)
        val roi = g.submat(Rect(x0, y0, size, size)).clone()
        val bytes = ByteArray(size * size)
        roi.get(0, 0, bytes)
        g.release(); roi.release()
        val vals = bytes.map { (it.toInt() and 0xFF).toDouble() }
        val mean = vals.average()
        val std = Math.sqrt(vals.sumOf { (it - mean) * (it - mean) } / vals.size)
        if (std < 10.0) return null
        return TemplateSpec(bytes, size, cx - x0, cy - y0, cx.toFloat() / bmp.width, cy.toFloat() / bmp.height)
    }

    /** Finds previously taught close buttons near where they were taught. */
    fun matchTemplates(bmp: Bitmap, specs: List<TemplateSpec>): List<Target> {
        if (specs.isEmpty()) return emptyList()
        val g = grayMat(bmp)
        val w = g.cols()
        val h = g.rows()
        val r = (w * 0.12).toInt()
        val out = ArrayList<Target>()
        for (s in specs) {
            val ex = (s.xFrac * w).toInt() - s.offX
            val ey = (s.yFrac * h).toInt() - s.offY
            val x0 = (ex - r).coerceAtLeast(0)
            val y0 = (ey - r).coerceAtLeast(0)
            val x1 = (ex + s.size + r).coerceAtMost(w)
            val y1 = (ey + s.size + r).coerceAtMost(h)
            if (x1 - x0 < s.size || y1 - y0 < s.size) continue
            val roi = g.submat(Rect(x0, y0, x1 - x0, y1 - y0))
            val tpl = Mat(s.size, s.size, CvType.CV_8UC1)
            tpl.put(0, 0, s.bytes)
            val res = Mat()
            Imgproc.matchTemplate(roi, tpl, res, Imgproc.TM_CCOEFF_NORMED)
            val mm = Core.minMaxLoc(res)
            if (mm.maxVal >= LEARNED_MATCH && mm.maxVal <= 1.001) {
                val cx = x0 + mm.maxLoc.x.toInt() + s.offX
                val cy = y0 + mm.maxLoc.y.toInt() + s.offY
                val half = s.size / 2
                out.add(Target(Box(cx - half, cy - half, cx + half, cy + half), "learned button", mm.maxVal.toFloat().coerceAtMost(0.99f)))
            }
            roi.release(); tpl.release(); res.release()
        }
        g.release()
        return out
    }

    /** Round ball candidate near the horizontal centre (Hough circles). */
    fun findBall(bmp: Bitmap): Box? {
        val g = grayMat(bmp)
        Imgproc.GaussianBlur(g, g, Size(5.0, 5.0), 1.5)
        val w = bmp.width
        val h = bmp.height
        val circles = Mat()
        Imgproc.HoughCircles(g, circles, Imgproc.HOUGH_GRADIENT, 1.0, w * 0.05, 100.0, 20.0, (w * 0.025).toInt(), (w * 0.08).toInt())
        var best: Box? = null
        var bestScore = Double.MAX_VALUE
        for (i in 0 until circles.cols()) {
            val c = circles.get(0, i) ?: continue
            val x = c[0]; val y = c[1]; val r = c[2]
            if (abs(x - w / 2.0) > w * 0.2 || y < h * 0.08 || y > h * 0.75) continue
            val score = abs(x - w / 2.0) + i * 3.0 // stronger accumulator first, closer to centre better
            if (score < bestScore) {
                bestScore = score
                best = Box((x - r).toInt(), (y - r).toInt(), (x + r).toInt(), (y + r).toInt())
            }
        }
        g.release(); circles.release()
        return best
    }

    private fun hueName(h: Double) = when {
        h < 8 || h >= 170 -> "red object"
        h < 22 -> "orange object"
        h < 35 -> "yellow object"
        h < 85 -> "green object"
        h < 100 -> "cyan object"
        h < 130 -> "blue object"
        h < 150 -> "purple object"
        else -> "pink object"
    }
}
