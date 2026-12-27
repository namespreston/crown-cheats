package com.crowncheats.app.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class RootState { UNKNOWN, GRANTED, DENIED, NO_SU, ERROR }

enum class CaptureFailure { NONE, NO_SU, ROOT_DENIED, SCREENCAP_FAILED, TIMEOUT, NO_OUTPUT, BAD_IMAGE, BLACK_SCREEN }

data class RootStatus(val state: RootState, val detail: String)

data class ShellResult(val exitCode: Int, val output: String, val timedOut: Boolean, val launchError: String?)

class CaptureResult(
    val failure: CaptureFailure,
    val message: String,
    val bitmap: Bitmap?,
    val width: Int,
    val height: Int,
    val fileBytes: Long,
    val millis: Long,
    val pngSignatureOk: Boolean,
) {
    val ok get() = failure == CaptureFailure.NONE && bitmap != null
}

/**
 * Screenshots through root: `su -c /system/bin/screencap -p <file>`.
 * No MediaProjection and no Accessibility Service. Only one root process runs at a time.
 */
class RootScreenCapture(cacheDir: File) {
    companion object {
        const val SCREENCAP = "/system/bin/screencap"
        private val SU_PATHS = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/vendor/bin/su",
            "/product/bin/su", "/debug_ramdisk/su", "/data/adb/magisk/su",
        )
        private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        /** True when every sampled pixel is (almost) black - what a blocked/secure screen capture returns. */
        fun isBlack(pixels: IntArray): Boolean {
            if (pixels.isEmpty()) return true
            for (p in pixels) {
                val r = p shr 16 and 255
                val g = p shr 8 and 255
                val b = p and 255
                if (r > 8 || g > 8 || b > 8) return false
            }
            return true
        }

        fun parseRoot(r: ShellResult): RootStatus = when {
            r.launchError != null -> RootStatus(RootState.NO_SU, "su binary not found or not executable (${r.launchError})")
            r.timedOut -> RootStatus(RootState.DENIED, "su did not answer in time - the root permission prompt may be waiting or blocked")
            r.output.contains("uid=0") -> RootStatus(RootState.GRANTED, "Root granted: ${r.output.trim().take(80)}")
            else -> RootStatus(RootState.DENIED, "su ran but root was not granted (exit ${r.exitCode}): ${r.output.trim().take(120)}")
        }
    }

    private val file = File(cacheDir, "root_screen.png")
    private val lock = Any()

    fun suBinaryPresent(): Boolean {
        val pathDirs = System.getenv("PATH")?.split(':').orEmpty().map { "$it/su" }
        return (SU_PATHS + pathDirs).any { File(it).let { f -> f.exists() && f.canExecute() } }
    }

    /** Runs one command as root. Serialised: never more than one su process at a time. */
    fun runSu(command: String, timeoutSec: Long): ShellResult = synchronized(lock) {
        var proc: Process? = null
        try {
            proc = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            proc.outputStream.close()
            if (!proc.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return ShellResult(-1, "", true, null)
            }
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            ShellResult(proc.exitValue(), out, false, null)
        } catch (e: IOException) {
            ShellResult(-1, "", false, e.message ?: "IOException")
        } catch (e: InterruptedException) {
            proc?.destroyForcibly()
            Thread.currentThread().interrupt()
            ShellResult(-1, "", true, null)
        } finally {
            proc?.let {
                runCatching { it.inputStream.close() }
                runCatching { it.errorStream.close() }
                it.destroy()
            }
        }
    }

    /** Verifies from inside this app that `su` really gives uid 0 (enabling root in VMOS does not guarantee it). */
    fun checkRoot(): RootStatus = parseRoot(runSu("id", 30))

    fun checkScreencap(): Pair<Boolean, String> {
        val r = runSu("test -x $SCREENCAP && echo screencap-ok", 15)
        return when {
            r.launchError != null -> false to "su unavailable: ${r.launchError}"
            r.output.contains("screencap-ok") -> true to "$SCREENCAP is available"
            else -> false to "$SCREENCAP not found or not executable"
        }
    }

    /**
     * Takes one screenshot and decodes it. [sampleSize] > 1 decodes a cheaper, smaller bitmap
     * (use 1 when exact pixel coordinates are needed).
     */
    fun capture(sampleSize: Int = 1): CaptureResult {
        val start = System.currentTimeMillis()
        fun fail(f: CaptureFailure, msg: String, bytes: Long = 0, sig: Boolean = false) =
            CaptureResult(f, msg, null, 0, 0, bytes, System.currentTimeMillis() - start, sig)

        file.delete() // a stale file must never be mistaken for a new capture
        val path = file.absolutePath
        val r = runSu("$SCREENCAP -p '$path' && chmod 666 '$path'", 15)
        when {
            r.launchError != null -> return fail(CaptureFailure.NO_SU, "su not available: ${r.launchError}")
            r.timedOut -> return fail(CaptureFailure.TIMEOUT, "screencap timed out after 15 s")
            r.exitCode != 0 -> {
                val denied = r.output.contains("denied", true) || r.output.contains("not allowed", true)
                return if (denied) fail(CaptureFailure.ROOT_DENIED, "Root denied: ${r.output.trim().take(160)}")
                else fail(CaptureFailure.SCREENCAP_FAILED, "screencap failed (exit ${r.exitCode}): ${r.output.trim().take(160)}")
            }
        }
        val bytes = file.length()
        if (!file.exists() || bytes <= 0L) return fail(CaptureFailure.NO_OUTPUT, "screencap reported success but the file is missing or empty")
        val sig = try {
            file.inputStream().use { s -> ByteArray(8).also { s.read(it) }.contentEquals(PNG_SIGNATURE) }
        } catch (e: IOException) {
            return fail(CaptureFailure.NO_OUTPUT, "Cannot read screenshot file: ${e.message}", bytes)
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize.coerceAtLeast(1) }
        val bmp = try {
            BitmapFactory.decodeFile(path, opts)
        } catch (e: OutOfMemoryError) {
            null
        } ?: return fail(CaptureFailure.BAD_IMAGE, "Screenshot file is not a valid image (${bytes} bytes)", bytes, sig)

        if (looksBlack(bmp)) {
            val w = bmp.width; val h = bmp.height
            bmp.recycle()
            return CaptureResult(
                CaptureFailure.BLACK_SCREEN,
                "Screenshot is completely black - VMOS or the app may block capture of this screen",
                null, w, h, bytes, System.currentTimeMillis() - start, sig,
            )
        }
        return CaptureResult(CaptureFailure.NONE, "OK", bmp, bmp.width, bmp.height, bytes, System.currentTimeMillis() - start, sig)
    }

    private fun looksBlack(bmp: Bitmap): Boolean {
        val n = 24
        val px = IntArray(n * n)
        var i = 0
        for (gy in 0 until n) for (gx in 0 until n) {
            px[i++] = bmp.getPixel(
                ((gx + 0.5f) / n * bmp.width).toInt().coerceIn(0, bmp.width - 1),
                ((gy + 0.5f) / n * bmp.height).toInt().coerceIn(0, bmp.height - 1),
            )
        }
        return isBlack(px)
    }

    fun deleteFile() { file.delete() }
}
