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
) {
    private class Pending(val d: Decision, val before: Perception, val at: Long)

    private var scope: CoroutineScope? = null
    private var job: Job? = null
    @Volatile private var paused = false

    fun isRunning() = job?.isActive == true

    fun start(cap: ScreenCaptureManager, onFinished: () -> Unit) {
        stop()
        paused = false
        actions.bind(cap)
        ads.reset(); gameDetector.reset()
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = sc
        state.update { UiState(running = true, status = "Starting", frameW = cap.captureW, frameH = cap.captureH) }
        logger.log("AI started")
        job = sc.launch {
            try {
                loop(cap)
            } finally {
                onFinished()
            }
        }
    }

    fun stop() {
        val had = job != null
        job?.cancel(); job = null
        scope?.cancel(); scope = null
        actions.bind(null)
        if (had) {
            state.update { it.copy(running = false, paused = false, status = "Stopped", objective = "Stopped", overlays = emptyList()) }
            logger.log("AI stopped")
        }
    }

    fun togglePause() {
        paused = !paused
        state.update { it.copy(paused = paused) }
        logger.log(if (paused) "Paused" else "Resumed")
    }

    private suspend fun loop(cap: ScreenCaptureManager) {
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

        while (scope?.isActive == true) {
            delay(350)
            try {
                val now = System.currentTimeMillis()
                val dt = now - lastTick
                lastTick = now
                val frame = cap.latest() ?: continue
                val s = settings.settings.value

                if (s.gamePackage.isBlank()) {
                    publishIdle(frame, "Select a game to begin"); continue
                }
                if (!AccessibilityManager.enabled.value) {
                    if (!warnedA11y) { logger.log("Accessibility service is off - enable it so Crown Cheats can tap", "WARN"); warnedA11y = true }
                    publishIdle(frame, "Accessibility service disabled"); continue
                }
                warnedA11y = false

                val fgGame = AccessibilityManager.foregroundPackage == s.gamePackage
                if (fgGame && !wasGameFg) logger.log("${s.gameLabel.ifBlank { s.gamePackage }} detected in foreground")
                if (!fgGame && wasGameFg) { logger.log("Game left the foreground"); pending = null; prev = null }
                wasGameFg = fgGame
                if (!fgGame) {
                    publishIdle(frame, ScreenState.NOT_ACTIVE.label, ScreenState.NOT_ACTIVE); continue
                }

                val p = perception.perceive(frame, prev, true, AccessibilityManager.foregroundClass)
                prev = frame

                if (p.screen == ScreenState.GAMEPLAY && !adEpisode) {
                    playMs += dt
                    while (playMs >= 1000) { stats.addPlayTime(1); playMs -= 1000 }
                }

                var decision: Decision? = null
                var targetBox: Box? = null

                if (p.ad.isAd) {
                    adGone = 0
                    pending?.let {
                        learning.observe(s.gamePackage, it.d.context, it.d.action, learning.reward(it.before, p), it.d.context, it.d.nextCandidates)
                        logger.log("Last action '${it.d.label}' led to an ad - penalised", "WARN")
                    }
                    pending = null
                    if (!adEpisode) {
                        adEpisode = true
                        stats.adDetected()
                        logger.log("Advertisement detected: ${p.ad.reason}")
                    }
                    val t = p.ad.target
                    if (s.autoDismissAds && !paused && p.ad.phase == AdPhase.DISMISSABLE && t != null) {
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
                } else if (adEpisode) {
                    if (++adGone >= 2) {
                        adEpisode = false
                        if (awaitingVerify) { stats.adDismissed(); logger.log("Advertisement dismissed (verified gone)") }
                        else logger.log("Advertisement ended on its own")
                        logger.log("Gameplay resumed")
                        awaitingVerify = false; dismissAttempts = 0; gaveUpLogged = false
                        ads.reset()
                    }
                } else if (s.autoplay && !paused) {
                    pending?.let {
                        if (now - it.at >= 350) {
                            val r = learning.reward(it.before, p)
                            learning.observe(s.gamePackage, it.d.context, it.d.action, r, it.d.context, it.d.nextCandidates)
                            pending = null
                        }
                    }
                    val minGap = if (p.screen == ScreenState.GAMEPLAY) 500L else 1800L
                    if (pending == null && now - lastActionAt >= minGap) {
                        val d = ai.decide(p, s.gamePackage)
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
                screen = p.screen,
                objective = when {
                    adEpisode -> if (p.ad.phase == AdPhase.DISMISSABLE) "Dismiss advertisement" else "Wait for advertisement to end"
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
