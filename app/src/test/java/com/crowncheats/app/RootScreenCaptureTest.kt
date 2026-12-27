package com.crowncheats.app

import com.crowncheats.app.core.RootScreenCapture
import com.crowncheats.app.core.RootState
import com.crowncheats.app.core.ShellResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootScreenCaptureTest {
    @Test fun uidZeroMeansRootGranted() {
        val r = RootScreenCapture.parseRoot(ShellResult(0, "uid=0(root) gid=0(root)", false, null))
        assertEquals(RootState.GRANTED, r.state)
    }

    @Test fun missingSuIsReported() {
        assertEquals(RootState.NO_SU, RootScreenCapture.parseRoot(ShellResult(-1, "", false, "No such file")).state)
    }

    @Test fun suThatRunsAsNormalUserIsDenied() {
        assertEquals(RootState.DENIED, RootScreenCapture.parseRoot(ShellResult(0, "uid=10123(u0_a123)", false, null)).state)
        assertEquals(RootState.DENIED, RootScreenCapture.parseRoot(ShellResult(-1, "", true, null)).state)
    }

    @Test fun blackScreenIsDetected() {
        assertTrue(RootScreenCapture.isBlack(IntArray(100) { 0xFF000000.toInt() }))
        assertFalse(RootScreenCapture.isBlack(IntArray(100) { if (it == 5) 0xFF204060.toInt() else 0xFF000000.toInt() }))
    }

    @Test fun captureSizeKeepsAspectAndEvenSides() {
        val (w, h) = com.crowncheats.app.core.RootScreenshotCapture.captureSize(1080, 2400)
        assertEquals(1000, h)
        assertEquals(450, w)
        assertTrue(w % 2 == 0 && h % 2 == 0)
    }
}
