package com.crowncheats.app.core

/** Classifies what the game is currently showing from OCR text + motion. */
class GameDetector {
    companion object {
        private val VICTORY = listOf("victory", "level complete", "level cleared", "stage clear", "you win", "you won", "congratulations", "well done")
        private val GAME_OVER = listOf("game over", "smashed", "curse", "you lose", "you lost", "defeat", "you died", "level failed", "try again", "failed")
        private val PAUSED = listOf("paused", "game paused")
        private val LOADING = listOf("loading")
        private val MENU = listOf("tap to start", "tap to play", "play", "start", "new game", "continue", "settings", "leaderboard", "next level")
    }

    private val history = ArrayDeque<Pair<ScreenState, Float>>()

    fun reset() = history.clear()

    fun classify(
        foregroundIsGame: Boolean,
        ad: AdResult,
        texts: List<TextBlock>,
        motion: Float,
        brightness: Pair<Float, Float>,
    ): Pair<ScreenState, Float> {
        val raw = classifyRaw(foregroundIsGame, ad, texts, motion, brightness)
        history.addLast(raw)
        while (history.size > 3) history.removeFirst()
        val top = history.groupBy { it.first }.maxByOrNull { it.value.size }!!
        val conf = top.value.map { it.second }.average().toFloat() * (top.value.size / history.size.toFloat())
        return top.key to conf
    }

    private fun classifyRaw(
        fg: Boolean,
        ad: AdResult,
        texts: List<TextBlock>,
        motion: Float,
        brightness: Pair<Float, Float>,
    ): Pair<ScreenState, Float> {
        if (!fg) return ScreenState.NOT_ACTIVE to 1f
        if (ad.isAd) return ScreenState.AD to 0.9f
        val all = texts.joinToString(" | ") { it.text.lowercase() }
        fun has(words: List<String>) = words.any { all.contains(it) }
        return when {
            has(VICTORY) -> ScreenState.VICTORY to 0.85f
            has(GAME_OVER) -> ScreenState.GAME_OVER to 0.85f
            has(PAUSED) -> ScreenState.PAUSED to 0.85f
            has(LOADING) || (brightness.second < 6f && motion < 0.01f) -> ScreenState.LOADING to 0.7f
            motion < 0.06f && has(MENU) -> ScreenState.MENU to 0.75f
            motion >= 0.02f -> ScreenState.GAMEPLAY to (0.5f + motion * 5f).coerceAtMost(0.95f)
            else -> ScreenState.GAMEPLAY to 0.45f
        }
    }
}
