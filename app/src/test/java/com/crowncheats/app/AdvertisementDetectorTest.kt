package com.crowncheats.app

import com.crowncheats.app.core.AdPhase
import com.crowncheats.app.core.AdvertisementDetector
import com.crowncheats.app.core.Box
import com.crowncheats.app.core.TextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AdvertisementDetectorTest {
    private val w = 1000
    private val h = 2000
    private fun t(s: String, l: Int, tp: Int, r: Int, b: Int) = TextBlock(s, Box(l, tp, r, b))

    @Test fun plainGameplayIsNotAnAd() {
        val r = AdvertisementDetector().analyze(listOf(t("Score", 10, 10, 100, 50), t("120", 900, 20, 960, 60)), emptyList(), "com.game.Main", w, h)
        assertEquals(AdPhase.NONE, r.phase)
    }

    @Test fun skipAdIsOnlyClickedAfterTwoStableFrames() {
        val d = AdvertisementDetector()
        val texts = listOf(t("Skip Ad", 800, 100, 950, 160))
        assertEquals(AdPhase.WAITING, d.analyze(texts, emptyList(), "", w, h).phase)
        val r = d.analyze(texts, emptyList(), "", w, h)
        assertEquals(AdPhase.DISMISSABLE, r.phase)
        assertNotNull(r.target)
    }

    @Test fun countdownBlocksDismissal() {
        val d = AdvertisementDetector()
        val texts = listOf(t("Reward in 5", 700, 80, 950, 140), t("Close", 800, 100, 950, 160))
        repeat(3) {
            val r = d.analyze(texts, emptyList(), "com.google.android.gms.ads.AdActivity", w, h)
            assertEquals(AdPhase.COUNTDOWN, r.phase)
            assertNull(r.target)
        }
    }

    @Test fun closeWithoutAdEvidenceIsIgnored() {
        val d = AdvertisementDetector()
        repeat(3) { assertEquals(AdPhase.NONE, d.analyze(listOf(t("Close", 800, 100, 950, 160)), emptyList(), "com.game.Dialog", w, h).phase) }
    }

    @Test fun neverTargetsControlsNextToInstall() {
        val d = AdvertisementDetector()
        val texts = listOf(t("Skip Ad", 800, 100, 950, 160), t("Install now", 820, 150, 960, 200))
        repeat(3) { assertNull(d.analyze(texts, emptyList(), "", w, h).target) }
    }

    @Test fun doneAfterReturningFromAdContextIsDismissable() {
        val d = AdvertisementDetector()
        val texts = listOf(t("Done", 850, 100, 960, 160))
        d.analyze(texts, emptyList(), "", w, h, adContext = true)
        val r = d.analyze(texts, emptyList(), "", w, h, adContext = true)
        assertEquals(AdPhase.DISMISSABLE, r.phase)
    }

    @Test fun doneWithoutAdContextIsIgnored() {
        val d = AdvertisementDetector()
        val texts = listOf(t("Done", 850, 100, 960, 160))
        repeat(3) { assertNull(d.analyze(texts, emptyList(), "", w, h).target) }
    }

    @Test fun closeNextToPromoButtonIsRejected() {
        val d = AdvertisementDetector()
        val texts = listOf(t("Done", 850, 1700, 960, 1760))
        val promo = listOf(Box(700, 1690, 990, 1780))
        repeat(3) { assertNull(d.analyze(texts, emptyList(), "", w, h, promos = promo).target) }
    }
}
