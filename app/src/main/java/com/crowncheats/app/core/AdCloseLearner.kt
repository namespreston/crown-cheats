package com.crowncheats.app.core

import android.graphics.Bitmap
import com.crowncheats.app.data.CloseSample
import com.crowncheats.app.data.CrownDao
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Learns from the user's demonstrations how ads are closed in a particular game.
 * Each demonstrated close tap is stored as an image template + position, and later
 * located again with OpenCV template matching. The foreground activity of the ad is also
 * remembered so that screens from the same ad network are recognised as ads.
 */
class AdCloseLearner(private val dao: CrownDao, private val image: ImageProcessor, private val logger: ActivityLogger) {
    companion object { const val TEMPLATE_SIZE = 80 }

    private val samples = CopyOnWriteArrayList<CloseSample>()
    private var specs: List<TemplateSpec> = emptyList()
    private var game: String? = null
    private val _count = MutableStateFlow(0)
    val count: StateFlow<Int> = _count

    @Volatile var learnedClasses: Set<String> = emptySet()
        private set

    @Synchronized
    fun load(g: String) {
        if (game == g) return
        game = g
        samples.clear()
        samples.addAll(dao.samples(g))
        refresh()
    }

    private fun refresh() {
        specs = samples.map { TemplateSpec(it.thumb, it.size, it.offX, it.offY, it.xFrac, it.yFrac) }
        learnedClasses = samples.filter { it.isForeign }.map { it.cls }.toSet()
        _count.value = samples.size
    }

    /** Records the control the user tapped in [before]. Returns false if it cannot be used as a template. */
    @Synchronized
    fun record(g: String, before: Bitmap, x: Int, y: Int, cls: String, foreign: Boolean): Boolean {
        load(g)
        val t = image.cropTemplate(before, x, y, TEMPLATE_SIZE) ?: return false
        val dup = image.matchTemplates(before, listOf(t)).any { Math.abs(it.box.cx - x) < 20 && Math.abs(it.box.cy - y) < 20 }
        if (dup) {
            logger.log("This close button was already learned")
            return true
        }
        val s = CloseSample(
            game = g, xFrac = t.xFrac, yFrac = t.yFrac, offX = t.offX, offY = t.offY, size = t.size,
            thumb = t.bytes, cls = cls, isForeign = foreign, time = System.currentTimeMillis(),
        )
        dao.insertSample(s)
        samples.add(0, s)
        refresh()
        return true
    }

    fun match(frame: Bitmap): List<Target> = image.matchTemplates(frame, specs)

    @Synchronized
    fun clear(g: String) {
        dao.deleteSamples(g)
        if (game == g) { samples.clear(); refresh() }
        logger.log("Forgot all taught close buttons")
    }
}
