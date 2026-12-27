package com.crowncheats.app.core

import android.graphics.Bitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/** Runs the perceive -> decide -> act -> evaluate loop. */
class AutomationCoordinator(
    private val settings: SettingsManager,
    private val perception: GamePerceptionEngine,
    private val ads: AdvertisementDetector,
    private val gameDetector: GameDetector,
    private val ai: AIController,
    private val learning: LearningEngine,
    private val actions: ActionController,
    private val state: GameStateManager,
    private val stats: StatisticsManager,
    private val logger: ActivityLogger,
    private val image: ImageProcessor,
    private val learner: AdCloseLearner,
) {
    private class Pending(val d: Decision, val before: Perception, val at: Long)
    private class Demo(val x: Int, val y: Int, val before: Bitmap, val cls: String, val foreign: Boolean, val at: Long)

    private val demos = java.util.concurrent.ConcurrentLinkedQueue<Demo>()
    @Volatile private var lastFrame: Bitmap? = null
    @Volatile private var teaching = false
    @Volatile private var teachUntil = 0L
    @Volatile private var cap: FrameSource? = null
    private val classCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun isTeaching() = teaching

    /** Teach mode: the user closes an ad themselves; Crown Cheats watches and learns the close control. */
    fun setTeaching(on: Boolean) {
        if (on && !isRunning()) { logger.log("Start the AI before teaching", "WARN"); return }
        teaching = on
        teachUntil = System.currentTimeMillis() + 180_000
        state.update { it.copy(teaching = on) }
        if (on) {
            AccessibilityManager.setTeachOverlay(true) { rx, ry -> onUserTap(rx, ry) }
            logger.log("Teach mode ON - close the ad yourself; Crown Cheats will learn the button you tap")
        } else {
            AccessibilityManager.setTeachOverlay(false)
            logger.log("Teach mode OFF")
        }
    }

    private fun onUserTap(rx: Float, ry: Float) {
        val c = cap ?: return
        val before = lastFrame ?: return
        val cls = AccessibilityManager.foregroundClass
        demos.add(Demo((rx * c.captureW / c.screenW).toInt(), (ry * c.captureH / c.screenH).toInt(), before, cls, isForeign(cls), System.currentTimeMillis()))
    }

    private fun mainClass(): String? = classCounts.maxByOrNull { it.value }?.takeIf { classCounts.values.sum() >= 8 }?.key

    private fun isForeign(cls: String): Boolean {
        val main = mainClass() ?: return false
        return cls.isNotBlank() && cls != main && !cls.startsWith("android.") && !cls.startsWith("androidx.") && !cls.startsWith("com.android.")
    }

    private fun processDemos(now: Long, frame: Bitmap, game: String) {
        while (true) {
            val d = demos.peek() ?: return
            if (now - d.at < 1200) return
            demos.poll()
            val changed = image.motion(d.before, frame)
            if (changed < 0.08f) {
                logger.log("Your tap did not change the screen - not learned")
            } else if (learner.record(game, d.before, d.x, d.y, d.cls, d.foreign)) {
                logger.log("Learned a close control at (${d.x},${d.y}) - ${learner.count.value} taught for this game")
            } else {
                logger.log("That spot is too plain to learn - tap the X/Close icon itself", "WARN")
            }
        }
    }

    private var scope: CoroutineScope? = null
    private var job: Job? = null
    @Volatile private var paused = false

    fun isRunning() = job?.isActive == true

    fun start(capture: FrameSource, onFinished: () -> Unit) {
        stop()
        cap = capture
        classCounts.clear()
        learner.load(settings.settings.value.gamePackage)
        paused = false
        actions.bind(capture)
        ads.reset(); gameDetector.reset()
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = sc
        state.update { UiState(running = true, status = "Starting", frameW = capture.captureW, frameH = capture.captureH) }
        logger.log("AI started")
        job = sc.launch {
            try {
                loop(capture)
            } finally {
                onFinished()
            }
        }
    }

    fun stop() {
        if (teaching) { teaching = false; AccessibilityManager.setTeachOverlay(false) }
        demos.clear()
        val had = job != null
        job?.cancel(); job = null
        scope?.cancel(); scope = null
        actions.bind(null)
        if (had) {
            state.update { it.copy(running = false, paused = false, teaching = false, status = "Stopped", objective = "Stopped", overlays = emptyList()) }
            logger.log("AI stopped")
        }
    }

    fun togglePause() {
        paused = !paused
        state.update { it.copy(paused = paused) }
        logger.log(if (paused) "Paused" else "Resumed")
    }

    private suspend fun loop(capt: FrameSource) {
        var prev: Bitmap? = null
        var lastTick = System.currentTimeMillis()
        var playMs = 0L
        var wasGameFg = false
        var adEpisode = false
        var adGone = 0
        var awaitingVerify = false
        var dismissAttempts = 0
        var lastDismissAt = 0L
        var pending: Pending? = null
        var lastActionAt = 0L
        var warnedA11y = false
        var gaveUpLogged = false
        var leftForExternal = false
        var adContextUntil = 0L
        var lastAdSeenAt = 0L
        var candSeen = false
        var noCandFrames = 0
        var fast = false
        var awayAt = 0L
        var returnTries = 0
        var lastReturnAt = 0L
        var lastNodeAt = 0L
        var nodeTexts: List<TextBlock> = emptyList()
        var nodeTargets: List<Target> = emptyList()

        while (scope?.isActive == true) {
            delay(if (fast) 110 else 350)
            try {
                val now = System.currentTimeMillis()
                val dt = now - lastTick
                lastTick = now
                val frame = capt.latest() ?: continue
                lastFrame = frame
                val s = settings.settings.value
                processDemos(now, frame, s.gamePackage)
                if (teaching && now > teachUntil) { logger.log("Teach mode timed out"); setTeaching(false) }

                if (s.gamePackage.isBlank()) {
                    publishIdle(frame, "Select a game to begin"); continue
                }
                if (!AccessibilityManager.enabled.value) {
                    if (!warnedA11y) { logger.log("Accessibility service is off - enable it so Crown Cheats can tap", "WARN"); warnedA11y = true }
                    publishIdle(frame, "Accessibility service disabled"); continue
                }
                warnedA11y = false

                val activePkg = AccessibilityManager.activePackage() ?: AccessibilityManager.foregroundPackage
                val fgGame = activePkg == s.gamePackage
                if (fgGame && !wasGameFg) logger.log("${s.gameLabel.ifBlank { s.gamePackage }} detected in foreground")
                if (!fgGame && wasGameFg) {
                    logger.log("Game left the foreground")
                    pending = null; prev = null; fast = false
                    if (adEpisode || now - lastAdSeenAt < 60_000 || activePkg?.contains("vending") == true) {
                        leftForExternal = true
                        logger.log("Ad opened outside the game ($activePkg) - not touching it, returning to the game")
                    }
                }
                if (fgGame && wasGameFg.not() && leftForExternal) {
                    leftForExternal = false
                    adContextUntil = now + 120_000
                    if (!adEpisode) adEpisode = true
                    candSeen = false; noCandFrames = 0; dismissAttempts = 0; gaveUpLogged = false
                    ads.reset()
                    logger.log("Back in the game after an ad - looking for a Close/X/Skip control")
                }
                wasGameFg = fgGame
                if (!fgGame) {
                    if (awayAt == 0L) { awayAt = now; returnTries = 0 }
                    val away = now - awayAt
                    val ownApp = activePkg == "com.crowncheats.app"
                    // Hands-free: leave store/ad pages with Back, then relaunch the game if that did not work.
                    if (s.autoplay && !paused && !teaching && away > 1500 && now - lastReturnAt > 2500) {
                        lastReturnAt = now
                        returnTries++
                        if (!ownApp && returnTries % 3 != 0 && returnTries <= 6) {
                            logger.log("Not in the game ($activePkg) - going back")
                            AccessibilityManager.back()
                        } else {
                            logger.log("Relaunching ${s.gameLabel.ifBlank { s.gamePackage }}")
                            AccessibilityManager.launchGame(s.gamePackage)
                        }
                    }
                    val st = if (leftForExternal) "Ad opened outside the game - returning to it" else ScreenState.NOT_ACTIVE.label
                    publishIdle(frame, st, ScreenState.NOT_ACTIVE); continue
                }

                awayAt = 0L
                val adContext = now < adContextUntil
                if (adContextUntil != 0L && !adContext) { adContextUntil = 0; if (adEpisode && !awaitingVerify) { adEpisode = false; ads.reset(); logger.log("Ad context timed out - gameplay resumed") } }
                if (adContext || adEpisode || !fast || now - lastNodeAt > 1500) {
                    lastNodeAt = now
                    val nodes = AccessibilityManager.nodes()
                    val sw = capt.screenW.toFloat(); val sh = capt.screenH.toFloat()
                    val fx = capt.captureW / sw; val fy = capt.captureH / sh
                    fun box(n: AccessibilityManager.NodeInfo) = Box((n.rect.left * fx).toInt(), (n.rect.top * fy).toInt(), (n.rect.right * fx).toInt(), (n.rect.bottom * fy).toInt())
                    nodeTexts = nodes.filter { it.text.isNotBlank() }.map { TextBlock(it.text, box(it)) }
                    nodeTargets = nodes.filter {
                        val id = it.id.lowercase()
                        (id.contains("close") || id.contains("dismiss") || id.contains("skip")) && it.rect.width() < sw * 0.25f && it.rect.height() < sw * 0.25f
                    }.map { Target(box(it), "node:" + it.id.substringAfterLast('/'), 0.92f) }
                }

                val cls = AccessibilityManager.foregroundClass
                val p = perception.perceive(frame, prev, true, cls, isForeign(cls), nodeTexts, nodeTargets, adContext, fast)
                prev = frame

                if (p.screen == ScreenState.GAMEPLAY && !p.ad.isAd && cls.isNotBlank()) classCounts.merge(cls, 1, Int::plus)
                if (p.screen == ScreenState.GAMEPLAY && !adEpisode) {
                    playMs += dt
                    while (playMs >= 1000) { stats.addPlayTime(1); playMs -= 1000 }
                }

                var decision: Decision? = null
                var targetBox: Box? = null

                if (p.ad.isAd) lastAdSeenAt = now
                if (p.ad.candidates > 0) { candSeen = true; noCandFrames = 0 } else noCandFrames++
                if (adContext && adEpisode && ((awaitingVerify && noCandFrames >= 2) || (candSeen && noCandFrames >= 3))) {
                    if (awaitingVerify) { stats.adDismissed(); logger.log("Advertisement dismissed (verified gone)") }
                    else logger.log("Advertisement closed")
                    logger.log("Gameplay resumed")
                    adEpisode = false; adContextUntil = 0; awaitingVerify = false; dismissAttempts = 0; gaveUpLogged = false
                    candSeen = false; noCandFrames = 0; ads.reset()
                    publish(p, null, null, false); continue
                }

                if (p.ad.isAd || (adContext && adEpisode)) {
                    adGone = 0
                    pending?.let {
                        learning.observe(s.gamePackage, it.d.context, it.d.action, learning.reward(it.before, p), it.d.context, it.d.nextCandidates)
                        logger.log("Last action '${it.d.label}' led to an ad - penalised", "WARN")
                    }
                    pending = null
                    fast = false
                    if (!adEpisode) {
                        adEpisode = true
                        stats.adDetected()
                        logger.log("Advertisement detected: ${p.ad.reason}")
                    }
                    val t = p.ad.target
                    if (s.autoDismissAds && !paused && !teaching && p.ad.phase == AdPhase.DISMISSABLE && t != null) {
                        targetBox = t.box
                        if (now - lastDismissAt > 2500) {
                            if (dismissAttempts < 3) {
                                dismissAttempts++
                                lastDismissAt = now
                                logger.log("Tapping close control '${t.label}' (confidence ${(t.confidence * 100).toInt()}%, attempt $dismissAttempts)")
                                if (actions.tap(t.box.cx, t.box.cy)) awaitingVerify = true
                            } else if (!gaveUpLogged) {
                                gaveUpLogged = true
                                logger.log("Close control did not remove the ad after 3 attempts - waiting", "WARN")
                            }
                        }
                    }
                } else if (adEpisode && !adContext) {
                    if (++adGone >= 2) {
                        adEpisode = false
                        if (awaitingVerify) { stats.adDismissed(); logger.log("Advertisement dismissed (verified gone)") }
                        else logger.log("Advertisement ended on its own")
                        logger.log("Gameplay resumed")
                        awaitingVerify = false; dismissAttempts = 0; gaveUpLogged = false
                        ads.reset()
                    }
                } else if (s.autoplay && !paused && !teaching) {
                    pending?.let {
                        if (now - it.at >= 350) {
                            val r = learning.reward(it.before, p)
                            learning.observe(s.gamePackage, it.d.context, it.d.action, r, it.d.context, it.d.nextCandidates)
                            pending = null
                        }
                    }
                    val helixGame = ai.isHelixGame(s.gameLabel)
                    fast = helixGame && p.screen == ScreenState.GAMEPLAY
                    val minGap = if (fast) 120L else if (p.screen == ScreenState.GAMEPLAY) 500L else 1800L
                    if (pending == null && now - lastActionAt >= minGap) {
                        val d = ai.decide(p, s.gamePackage, s.gameLabel, s.helixTap)
                        decision = d
                        if (d.kind != ActionKind.WAIT) {
                            targetBox = Box(d.x - 14, d.y - 14, d.x + 14, d.y + 14)
                            val ok = if (d.kind == ActionKind.TAP) actions.tap(d.x, d.y) else actions.swipe(d.x, d.y, d.x2, d.y2)
                            if (ok) {
                                lastActionAt = System.currentTimeMillis()
                                if (d.learn) pending = Pending(d, p, lastActionAt)
                            }
                        }
                    }
                }

                publish(p, decision, targetBox, adEpisode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.log("Loop error: ${e.javaClass.simpleName}: ${e.message}", "ERROR")
                delay(1000)
            }
        }
    }

    private fun publishIdle(frame: Bitmap, status: String, screen: ScreenState? = null) {
        state.update {
            it.copy(
                status = status, screen = screen, preview = frame, overlays = emptyList(),
                objective = if (screen == ScreenState.NOT_ACTIVE) "Open the selected game" else status,
                adStatus = AdPhase.NONE.label, confidence = 0f,
            )
        }
    }

    private fun publish(p: Perception, d: Decision?, target: Box?, adEpisode: Boolean) {
        val ov = ArrayList<Overlay>()
        p.texts.take(25).forEach { ov.add(Overlay(it.box, it.text, OverlayKind.TEXT)) }
        p.objects.forEach { ov.add(Overlay(it.box, it.label, OverlayKind.OBJECT)) }
        p.glyphs.forEach { ov.add(Overlay(it.box, "X ${(it.confidence * 100).toInt()}%", OverlayKind.AD_CONTROL)) }
        p.ad.target?.let { ov.add(Overlay(it.box, "close: ${it.label}", OverlayKind.AD_CONTROL)) }
        target?.let { ov.add(Overlay(it, "target", OverlayKind.TARGET)) }
        state.update {
            it.copy(
                status = p.screen.label,
                frameW = p.frame.width, frameH = p.frame.height,
                screen = p.screen,
                objective = when {
                    adEpisode -> if (p.ad.phase == AdPhase.DISMISSABLE) "Dismiss advertisement" else "Wait for advertisement to end"
                    teaching -> "Teach mode - you close the ad, I learn"
                    paused || !settings.settings.value.autoplay -> "Autoplay off - observing"
                    d != null -> d.objective
                    else -> it.objective
                },
                confidence = if (adEpisode) p.ad.target?.confidence ?: p.screenConfidence else d?.confidence ?: p.screenConfidence,
                adStatus = if (p.ad.isAd) "${p.ad.phase.label} (${p.ad.reason})" else AdPhase.NONE.label,
                preview = p.frame,
                overlays = ov,
                variables = p.variables,
                learnedStates = learning.learnedStates,
            )
        }
    }
}
