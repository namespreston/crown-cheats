package com.crowncheats.app.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.DisplayMetrics
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedInputStream
import java.io.IOException
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicReference

/** Where the AI gets its frames from: root screenshots (primary) or MediaProjection (optional). */
interface FrameSource {
    val screenW: Int
    val screenH: Int
    val captureW: Int
    val captureH: Int

    /** Newest frame not yet handed out, or null. The caller owns the returned bitmap. */
    fun latest(): Bitmap?
    fun release()
}

enum class CaptureState { STOPPED, STARTING, RUNNING, RECOVERING, FAILED }

data class CaptureStatus(
    val state: CaptureState = CaptureState.STOPPED,
    val rootStatus: RootStatus = RootStatus(RootState.UNKNOWN, "Not checked yet"),
    val fps: Float = 0f,
    val message: String = "Not running",
    val mode: String = "",
    val frames: Long = 0,
    val failures: Long = 0,
)

/**
 * Root screenshot source: keeps one persistent `su` shell and runs `screencap -p` in it, reading the PNG from
 * stdout (framed by the PNG chunk structure, so no temp files and no new process per shot).
 * No MediaProjection is involved, so it cannot collide with other apps' projection sessions.
 *
 * Only ONE decoded frame is ever pending: if the consumer has not taken it, no new screenshot is taken.
 * Temporary failures restart the shell with back-off; root denial / missing su is fatal and is reported.
 * It never falls back to MediaProjection. If the stdout stream proves unusable (e.g. su allocates a pty and
 * corrupts binary output) it switches to root *file* capture, which is still root-based.
 */
class RootScreenshotCapture(
    ctx: Context,
    private val status: MutableStateFlow<CaptureStatus>,
    private val intervalMs: () -> Long,
    private val logger: ActivityLogger,
) : FrameSource {
    companion object {
        const val TARGET_LONG_SIDE = 1000
        private const val SCREENCAP_CMD = "${RootScreenCapture.SCREENCAP} -p"
        private const val MAX_PNG_BYTES = 48 * 1024 * 1024
        private val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        /** Capture size for a screen: long side ~1000 px, even numbers. */
        fun captureSize(w: Int, h: Int): Pair<Int, Int> {
            val scale = TARGET_LONG_SIDE.toFloat() / maxOf(w, h)
            return ((w * scale).toInt() and 1.inv()).coerceAtLeast(2) to ((h * scale).toInt() and 1.inv()).coerceAtLeast(2)
        }
    }

    private class FatalRoot(val state: RootState, msg: String) : Exception(msg)
    private class BlackFrame(msg: String) : Exception(msg)
    private class FrameError(msg: String) : Exception(msg)

    @Volatile override var screenW = 0
        private set
    @Volatile override var screenH = 0
        private set
    @Volatile override var captureW = 0
        private set
    @Volatile override var captureH = 0
        private set

    private val pending = AtomicReference<Bitmap?>()
    private val fileCapture = RootScreenCapture(ctx.cacheDir)
    @Volatile private var running = false
    private var worker: Thread? = null
    private var watchdog: Thread? = null
    @Volatile private var deadline = Long.MAX_VALUE
    @Volatile private var proc: Process? = null
    @Volatile private var lastStderr = ""
    @Volatile var onFatal: (() -> Unit)? = null

    private var shellIn: BufferedInputStream? = null
    private var shellOut: java.io.OutputStream? = null
    private var buf = ByteArray(2 * 1024 * 1024)
    private var bufLen = 0
    private var fileMode = false
    private var streamFailures = 0
    private val stamps = ArrayDeque<Long>()
    private var frames = 0L
    private var failures = 0L
    private var lastPublish = 0L

    init {
        val m = DisplayMetrics()
        @Suppress("DEPRECATION")
        (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
        setDims(m.widthPixels, m.heightPixels)
    }

    private fun setDims(w: Int, h: Int) {
        if (w == screenW && h == screenH) return
        screenW = w; screenH = h
        val (cw, ch) = captureSize(w, h)
        captureW = cw; captureH = ch
    }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        frames = 0; failures = 0; streamFailures = 0; fileMode = false; stamps.clear()
        publish(CaptureState.STARTING, "Requesting root...", force = true)
        watchdog = Thread({
            while (running) {
                if (System.currentTimeMillis() > deadline) {
                    deadline = Long.MAX_VALUE
                    proc?.destroyForcibly() // unblocks a read that is stuck
                }
                try { Thread.sleep(250) } catch (e: InterruptedException) { return@Thread }
            }
        }, "crown-root-watchdog").apply { isDaemon = true; start() }
        worker = Thread({ loop() }, "crown-root-capture").apply { isDaemon = true; start() }
    }

    override fun latest(): Bitmap? = pending.getAndSet(null)

    @Synchronized
    override fun release() {
        running = false
        worker?.interrupt(); watchdog?.interrupt()
        closeShell()
        if (Thread.currentThread() !== worker) runCatching { worker?.join(1500) }
        worker = null; watchdog = null
        pending.getAndSet(null)?.recycle()
        fileCapture.deleteFile()
        buf = ByteArray(2 * 1024 * 1024)
        status.value = status.value.copy(state = CaptureState.STOPPED, fps = 0f, message = "Stopped")
    }

    private fun loop() {
        var backoff = 500L
        while (running) {
            val t0 = System.currentTimeMillis()
            try {
                if (!fileMode && proc == null) openShell()
                if (pending.get() != null) { // consumer has not taken the last frame: do no work
                    Thread.sleep(15)
                    continue
                }
                val bmp = if (fileMode) captureViaFile() else captureViaShell()
                val old = pending.getAndSet(bmp)
                old?.recycle()
                backoff = 500L
                streamFailures = 0
                frames++
                recordFrame(System.currentTimeMillis())
                val wait = intervalMs() - (System.currentTimeMillis() - t0)
                if (wait > 0) Thread.sleep(wait) else Thread.sleep(5)
            } catch (e: InterruptedException) {
                return
            } catch (e: FatalRoot) {
                if (!running) return
                failures++
                val rs = RootStatus(e.state, e.message ?: "Root unavailable")
                status.value = status.value.copy(state = CaptureState.FAILED, rootStatus = rs, message = rs.detail, fps = 0f, failures = failures)
                logger.log("Root capture stopped: ${rs.detail}", "ERROR")
                running = false
                closeShell()
                onFatal?.invoke()
                return
            } catch (e: Exception) {
                if (!running) return
                failures++
                val black = e is BlackFrame
                if (!black && !fileMode && ++streamFailures >= 3) {
                    fileMode = true
                    logger.log("Root shell stream is unreliable - using per-shot root file capture", "WARN")
                }
                val msg = (e.message ?: e.javaClass.simpleName) + if (lastStderr.isNotBlank() && !black) " [$lastStderr]" else ""
                closeShell()
                publish(CaptureState.RECOVERING, "Retrying in ${backoff / 1000.0} s: $msg", force = true)
                if (failures == 1L || failures % 20 == 0L) logger.log("Root capture problem: $msg", "WARN")
                try { Thread.sleep(if (black) 1000 else backoff) } catch (ie: InterruptedException) { return }
                backoff = (backoff * 2).coerceAtMost(5000L)
            }
        }
    }

    // ---- persistent root shell -------------------------------------------------------------

    private fun openShell() {
        publish(CaptureState.STARTING, "Requesting root...", force = true)
        val p = try {
            ProcessBuilder("su").start()
        } catch (e: IOException) {
            throw FatalRoot(RootState.NO_SU, "su binary not found or not executable (${e.message})")
        }
        proc = p
        shellIn = BufferedInputStream(p.inputStream, 64 * 1024)
        shellOut = p.outputStream
        lastStderr = ""
        Thread({
            try {
                p.errorStream.bufferedReader().forEachLine { lastStderr = it.take(160) }
            } catch (e: IOException) { /* shell closed */ }
        }, "crown-root-stderr").apply { isDaemon = true; start() }

        send("id")
        deadline = System.currentTimeMillis() + 30_000 // the root permission prompt can take a while
        val line = try { readLine() } finally { deadline = Long.MAX_VALUE }
        val st = RootScreenCapture.parseRoot(ShellResult(0, line ?: "", line == null, null))
        status.value = status.value.copy(rootStatus = st)
        if (st.state != RootState.GRANTED) throw FatalRoot(st.state, st.detail)
        publish(CaptureState.RUNNING, "Root shell ready", force = true)
    }

    private fun closeShell() {
        val p = proc ?: return
        proc = null
        runCatching { shellOut?.write("exit\n".toByteArray()); shellOut?.flush() }
        runCatching { shellOut?.close() }
        runCatching { shellIn?.close() }
        runCatching { p.errorStream.close() }
        p.destroyForcibly()
        shellIn = null; shellOut = null
    }

    private fun send(cmd: String) {
        val o = shellOut ?: throw IOException("root shell closed")
        o.write("$cmd\n".toByteArray())
        o.flush()
    }

    private fun readByte(): Int = (shellIn ?: throw IOException("root shell closed")).read()

    private fun readLine(): String? {
        val sb = StringBuilder()
        while (true) {
            val b = readByte()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString()
            sb.append(b.toChar())
            if (sb.length > 512) return sb.toString()
        }
    }

    private fun readFully(n: Int) {
        if (bufLen + n > MAX_PNG_BYTES) throw FrameError("PNG too large")
        if (bufLen + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, bufLen + n))
        val input = shellIn ?: throw IOException("root shell closed")
        var got = 0
        while (got < n) {
            val r = input.read(buf, bufLen + got, n - got)
            if (r < 0) throw IOException("root shell ended mid-screenshot")
            got += r
        }
        bufLen += n
    }

    private fun be32(o: Int) = (buf[o].toInt() and 255 shl 24) or (buf[o + 1].toInt() and 255 shl 16) or (buf[o + 2].toInt() and 255 shl 8) or (buf[o + 3].toInt() and 255)

    private fun captureViaShell(): Bitmap {
        send(SCREENCAP_CMD)
        deadline = System.currentTimeMillis() + 10_000
        try {
            bufLen = 0
            readFully(8)
            for (i in 0 until 8) if (buf[i] != PNG_SIG[i]) throw FrameError("stdout is not a PNG (su may be using a pty)")
            while (true) { // chunk: length(4) type(4) data(length) crc(4); stop after IEND
                val at = bufLen
                readFully(8)
                val len = be32(at)
                if (len < 0 || len > MAX_PNG_BYTES) throw FrameError("corrupt PNG chunk")
                val isEnd = buf[at + 4] == 'I'.code.toByte() && buf[at + 5] == 'E'.code.toByte() &&
                    buf[at + 6] == 'N'.code.toByte() && buf[at + 7] == 'D'.code.toByte()
                readFully(len + 4)
                if (isEnd) break
            }
        } catch (e: IOException) {
            throw IOException(if (proc?.isAlive == false) "root shell died" else "screencap produced no data in time")
        } finally {
            deadline = Long.MAX_VALUE
        }
        return decode { opts -> BitmapFactory.decodeByteArray(buf, 0, bufLen, opts) }
    }

    private fun captureViaFile(): Bitmap {
        val r = fileCapture.capture(1)
        when (r.failure) {
            CaptureFailure.NONE -> {}
            CaptureFailure.NO_SU -> throw FatalRoot(RootState.NO_SU, r.message)
            CaptureFailure.ROOT_DENIED -> throw FatalRoot(RootState.DENIED, r.message)
            CaptureFailure.BLACK_SCREEN -> throw BlackFrame(r.message)
            else -> throw FrameError(r.message)
        }
        val full = r.bitmap!!
        setDims(full.width, full.height)
        status.value = status.value.copy(rootStatus = RootStatus(RootState.GRANTED, "Root granted"))
        return scaleToCapture(full)
    }

    private fun scaleToCapture(full: Bitmap): Bitmap {
        if (full.width == captureW && full.height == captureH) return full
        val s = Bitmap.createScaledBitmap(full, captureW, captureH, true)
        if (s !== full) full.recycle()
        return s
    }

    /** Decodes at a power-of-two reduction (cheap), then scales to the capture size. */
    private fun decode(decoder: (BitmapFactory.Options) -> Bitmap?): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decoder(bounds)
        if (bounds.outWidth <= 0) throw FrameError("screencap output is not a decodable image")
        setDims(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= TARGET_LONG_SIDE) sample *= 2
        val bmp = decoder(BitmapFactory.Options().apply { inSampleSize = sample }) ?: throw FrameError("could not decode screenshot")
        if (looksBlack(bmp)) {
            bmp.recycle()
            throw BlackFrame("screenshot is black - VMOS or the app may block capture of this screen")
        }
        status.value = status.value.copy(rootStatus = RootStatus(RootState.GRANTED, "Root granted"))
        return scaleToCapture(bmp)
    }

    private fun looksBlack(bmp: Bitmap): Boolean {
        val n = 20
        val px = IntArray(n * n)
        var i = 0
        for (gy in 0 until n) for (gx in 0 until n) {
            px[i++] = bmp.getPixel(((gx + 0.5f) / n * bmp.width).toInt().coerceIn(0, bmp.width - 1), ((gy + 0.5f) / n * bmp.height).toInt().coerceIn(0, bmp.height - 1))
        }
        return RootScreenCapture.isBlack(px)
    }

    // ---- status ----------------------------------------------------------------------------

    private fun recordFrame(now: Long) {
        stamps.addLast(now)
        while (stamps.size > 1 && now - stamps.first() > 5000) stamps.removeFirst()
        publish(CaptureState.RUNNING, if (fileMode) "Capturing (root file mode)" else "Capturing", force = false)
    }

    private fun publish(state: CaptureState, msg: String, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPublish < 500) return
        lastPublish = now
        val fps = if (stamps.size >= 2) (stamps.size - 1) * 1000f / (stamps.last() - stamps.first()).coerceAtLeast(1) else 0f
        val mode = if (fileMode) "root, file mode" else "root, persistent shell"
        status.value = status.value.copy(
            state = state, message = msg, fps = if (state == CaptureState.RUNNING) fps else 0f,
            mode = mode, frames = frames, failures = failures,
        )
    }
}
