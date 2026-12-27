package com.crowncheats.app.core

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

enum class DiagStatus { PASS, FAIL, INFO, SKIP }

data class DiagStep(val name: String, val status: DiagStatus, val detail: String)

data class RootUi(
    val rootStatus: RootStatus = RootStatus(RootState.UNKNOWN, "Not checked yet"),
    val screencap: String = "Not checked yet",
    val captureStatus: String = "Idle",
    val running: Boolean = false,
    val lastShot: String = "No screenshot yet",
    val lastDetection: String = "No detection yet",
    val matches: List<TemplateMatch> = emptyList(),
    val thumbnail: Bitmap? = null,
    val shots: Int = 0,
    val failures: Int = 0,
    val references: Int = 0,
    val diagRunning: Boolean = false,
    val diag: List<DiagStep> = emptyList(),
)

/**
 * Periodic root-screenshot detection. One worker thread runs every capture (so captures can never
 * overlap); screenshots are taken with a fixed delay between them, not continuously.
 */
class RootDetectionManager(
    private val capture: RootScreenCapture,
    private val matcher: TemplateMatcher,
    private val settings: SettingsManager,
    private val logger: ActivityLogger,
) {
    companion object {
        const val MIN_INTERVAL_MS = 500L
        private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    }

    private val _ui = MutableStateFlow(RootUi())
    val ui: StateFlow<RootUi> = _ui

    private var worker: ScheduledExecutorService? = null
    private var future: ScheduledFuture<*>? = null
    private var diagExec = Executors.newSingleThreadExecutor { Thread(it, "crown-root-diag").apply { isDaemon = true } }
    /** Called when detection ends by itself (e.g. root unavailable) so the foreground service can stop. */
    @Volatile var onFatal: (() -> Unit)? = null
    @Volatile private var lastErrorKey = ""

    fun isRunning() = future?.isCancelled == false && future?.isDone == false

    fun refreshReferences() = _ui.update { it.copy(references = matcher.referenceCount()) }

    @Synchronized
    fun start(intervalMs: Long = settings.settings.value.rootIntervalMs) {
        stop(silent = true)
        val interval = intervalMs.coerceAtLeast(MIN_INTERVAL_MS)
        val ex = Executors.newSingleThreadScheduledExecutor { Thread(it, "crown-root-capture").apply { isDaemon = true } }
        worker = ex
        lastErrorKey = ""
        _ui.update { it.copy(running = true, captureStatus = "Starting", references = matcher.referenceCount()) }
        logger.log("Root screenshot detection started (every ${interval / 1000.0} s)")
        future = ex.scheduleWithFixedDelay({ tick() }, 0, interval, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    fun stop(silent: Boolean = false) {
        future?.cancel(false)
        future = null
        worker?.shutdown() // lets an in-flight screencap finish, accepts nothing new
        worker = null
        capture.deleteFile()
        if (_ui.value.running) {
            _ui.update { it.copy(running = false, captureStatus = "Stopped") }
            if (!silent) logger.log("Root screenshot detection stopped")
        }
    }

    @Synchronized
    fun setInterval(ms: Long) {
        settings.update { it.copy(rootIntervalMs = ms.coerceIn(MIN_INTERVAL_MS, 60_000)) }
        if (isRunning()) start()
    }

    fun release() {
        stop(silent = true)
        diagExec.shutdownNow()
        matcher.release()
    }

    private fun tick() {
        try {
            val s = settings.settings.value
            if (_ui.value.rootStatus.state != RootState.GRANTED) {
                val st = capture.checkRoot()
                _ui.update { it.copy(rootStatus = st) }
                if (st.state != RootState.GRANTED) {
                    fatal("Root unavailable: ${st.detail}")
                    return
                }
            }
            val refs = matcher.referenceCount()
            // Without references there is nothing to match, so decode a cheap quarter-size image just to validate capture.
            val r = capture.capture(if (refs > 0) 1 else 4)
            val stamp = timeFmt.format(Date())
            if (!r.ok) {
                _ui.update {
                    it.copy(
                        captureStatus = "Failed: ${r.message}", failures = it.failures + 1,
                        lastShot = "$stamp - ${r.message}", references = refs,
                    )
                }
                if (r.failure == CaptureFailure.NO_SU || r.failure == CaptureFailure.ROOT_DENIED) {
                    _ui.update { it.copy(rootStatus = RootStatus(if (r.failure == CaptureFailure.NO_SU) RootState.NO_SU else RootState.DENIED, r.message)) }
                    fatal(r.message)
                } else logOnce(r.failure.name, "Screenshot failed: ${r.message}")
                return
            }
            val bmp = r.bitmap!!
            try {
                val thumb = thumbnail(bmp)
                var matches = emptyList<TemplateMatch>()
                val detection = if (refs == 0) "No reference images added - add some to enable detection" else {
                    matches = matcher.matchAll(bmp, s.rootThreshold)
                    val hits = matches.filter { it.found }
                    if (hits.isEmpty()) "No match ≥ ${(s.rootThreshold * 100).toInt()}% (best ${matches.maxOf { it.confidence }.times(100).toInt()}%)"
                    else hits.joinToString("; ") { "${it.name} at (${it.x},${it.y}) ${(it.confidence * 100).toInt()}%" }
                }
                _ui.update {
                    it.copy(
                        captureStatus = "Capturing OK", shots = it.shots + 1, references = refs, thumbnail = thumb, matches = matches,
                        lastShot = "$stamp - ${r.width}x${r.height}${if (refs == 0) " (preview size)" else ""}, ${r.fileBytes / 1024} KB, ${r.millis} ms",
                        lastDetection = "$stamp - $detection",
                    )
                }
                lastErrorKey = ""
            } finally {
                bmp.recycle()
            }
        } catch (e: Exception) {
            logOnce(e.javaClass.simpleName, "Detection error: ${e.javaClass.simpleName}: ${e.message}")
            _ui.update { it.copy(captureStatus = "Error: ${e.message}", failures = it.failures + 1) }
        }
    }

    private fun fatal(msg: String) {
        logger.log(msg, "ERROR")
        stop(silent = true)
        _ui.update { it.copy(captureStatus = msg) }
        onFatal?.invoke()
    }

    private fun logOnce(key: String, msg: String) {
        if (key != lastErrorKey) { lastErrorKey = key; logger.log(msg, "WARN") }
    }

    private fun thumbnail(src: Bitmap): Bitmap {
        val scale = 360f / maxOf(src.width, src.height)
        if (scale >= 1f) return src.copy(Bitmap.Config.ARGB_8888, false)
        return Bitmap.createScaledBitmap(src, (src.width * scale).toInt().coerceAtLeast(1), (src.height * scale).toInt().coerceAtLeast(1), true)
    }

    /** Checks root + screencap now (used by the "Check root" button). */
    fun checkRootAsync() {
        diagExec.execute {
            _ui.update { it.copy(rootStatus = RootStatus(RootState.UNKNOWN, "Checking... (accept the root prompt if shown)")) }
            val st = capture.checkRoot()
            val sc = if (st.state == RootState.GRANTED) capture.checkScreencap().second else "Not checked - root unavailable"
            _ui.update { it.copy(rootStatus = st, screencap = sc, references = matcher.referenceCount()) }
            logger.log("Root check: ${st.state} - ${st.detail}", if (st.state == RootState.GRANTED) "INFO" else "WARN")
        }
    }

    /** Runs the eight diagnostic checks. Stops running detection first. */
    fun runDiagnostics() {
        if (_ui.value.diagRunning) return
        stop(silent = true)
        _ui.update { it.copy(diagRunning = true, diag = emptyList()) }
        diagExec.execute {
            val steps = ArrayList<DiagStep>()
            fun add(n: String, s: DiagStatus, d: String) {
                steps.add(DiagStep(n, s, d))
                _ui.update { it.copy(diag = steps.toList()) }
            }
            try {
                val root = capture.checkRoot()
                _ui.update { it.copy(rootStatus = root) }
                add("1. Root access", if (root.state == RootState.GRANTED) DiagStatus.PASS else DiagStatus.FAIL, root.detail)
                if (root.state != RootState.GRANTED) return@execute

                val sc = capture.checkScreencap()
                _ui.update { it.copy(screencap = sc.second) }
                add("2. screencap available", if (sc.first) DiagStatus.PASS else DiagStatus.FAIL, sc.second)
                if (!sc.first) return@execute

                val r = capture.capture(1)
                add("3. Screenshot capture", if (r.failure == CaptureFailure.BLACK_SCREEN || r.ok) DiagStatus.PASS else DiagStatus.FAIL,
                    if (r.failure == CaptureFailure.BLACK_SCREEN || r.ok) "Captured in ${r.millis} ms" else r.message)
                if (r.failure != CaptureFailure.NONE && r.failure != CaptureFailure.BLACK_SCREEN) return@execute
                add("4. Valid image data", if (r.width > 0 && r.pngSignatureOk) DiagStatus.PASS else DiagStatus.FAIL,
                    "PNG signature ${if (r.pngSignatureOk) "ok" else "bad"}, ${r.width}x${r.height}, ${r.fileBytes / 1024} KB")
                if (r.failure == CaptureFailure.BLACK_SCREEN) {
                    add("5. Shows the real screen", DiagStatus.FAIL, r.message)
                    add("6-8", DiagStatus.SKIP, "Skipped: VMOS/app returned a black screenshot. Capture is not usable here.")
                    return@execute
                }
                val bmp = r.bitmap!!
                try {
                    val thumb = thumbnail(bmp)
                    _ui.update { it.copy(thumbnail = thumb) }
                    add("5. Shows the real screen", DiagStatus.INFO, "Not black. Compare the preview below with your screen - this cannot be checked automatically.")
                    val (st7, txt7) = selfTest(bmp)
                    add("7. Image recognition", st7, txt7)
                } finally {
                    bmp.recycle()
                }
                // 6 + 8: real scheduler, short interval
                val before = _ui.value.shots
                start(1000)
                val deadline = System.currentTimeMillis() + 20_000
                while (System.currentTimeMillis() < deadline && _ui.value.shots < before + 2 && _ui.value.running) Thread.sleep(200)
                val got = _ui.value.shots - before
                add("6. Periodic capture", if (got >= 2) DiagStatus.PASS else DiagStatus.FAIL, "$got scheduled screenshots in the test window")
                stop(silent = true)
                val atStop = _ui.value.shots
                Thread.sleep(2500)
                val after = _ui.value.shots
                add("8. Stop", if (after - atStop <= 1 && !_ui.value.running) DiagStatus.PASS else DiagStatus.FAIL,
                    if (after - atStop <= 1) "No captures after stop" else "${after - atStop} captures after stop")
            } catch (e: Exception) {
                add("Diagnostics", DiagStatus.FAIL, "${e.javaClass.simpleName}: ${e.message}")
            } finally {
                _ui.update { it.copy(diagRunning = false) }
            }
        }
    }

    /** Cuts a patch out of the screenshot itself and checks the matcher finds it again at the right place. */
    private fun selfTest(bmp: Bitmap): Pair<DiagStatus, String> {
        val size = (minOf(bmp.width, bmp.height) / 6).coerceAtLeast(40)
        for (fy in listOf(0.5f, 0.3f, 0.7f, 0.15f, 0.85f)) for (fx in listOf(0.5f, 0.25f, 0.75f)) {
            val x = ((bmp.width - size) * fx).toInt()
            val y = ((bmp.height - size) * fy).toInt()
            val patch = Bitmap.createBitmap(bmp, x, y, size, size)
            val m = try { matcher.matchOne(bmp, patch, "self-test", 0.95f) } finally { patch.recycle() }
            if (m.found || m.confidence > 0f) {
                val ok = m.found && Math.abs(m.x - (x + size / 2)) <= 3 && Math.abs(m.y - (y + size / 2)) <= 3
                val txt = "Self-test patch expected (${x + size / 2},${y + size / 2}), matcher returned (${m.x},${m.y}) at ${(m.confidence * 100).toInt()}%. " +
                    "${matcher.referenceCount()} user reference image(s) loaded."
                return (if (ok) DiagStatus.PASS else DiagStatus.FAIL) to txt
            }
        }
        return DiagStatus.FAIL to "Screen is too uniform to build a test patch"
    }
}
