package com.crowncheats.app.core

import com.crowncheats.app.data.ActionRecord
import com.crowncheats.app.data.CrownDao
import com.crowncheats.app.data.QValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.random.Random

/**
 * Tabular Q-learning over (screen context, action) pairs, persisted in Room.
 * Rewards are measured from what actually happened on screen after each action.
 * Every action and its reward is also recorded for later analysis.
 */
class LearningEngine(private val dao: CrownDao) {
    companion object {
        const val ALPHA = 0.3f
        const val GAMMA = 0.8f
        const val OPTIMISTIC_INIT = 0.3f
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val table = HashMap<String, QValue>()
    private var loadedGame: String? = null

    val learnedStates get() = table.values.map { it.context }.distinct().size

    @Synchronized
    fun load(game: String) {
        if (loadedGame == game) return
        table.clear()
        dao.qValues(game).forEach { table[key(it.context, it.action)] = it }
        loadedGame = game
    }

    private fun key(ctx: String, a: Int) = "$ctx#$a"
    private fun q(ctx: String, a: Int) = table[key(ctx, a)]?.value ?: OPTIMISTIC_INIT
    private fun visits(ctx: String, a: Int) = table[key(ctx, a)]?.visits ?: 0

    /** Epsilon-greedy choice among [candidates]; returns the action and a confidence in 0..1. */
    @Synchronized
    fun choose(context: String, candidates: List<Int>): Pair<Int, Float> {
        val total = candidates.sumOf { visits(context, it) }
        val epsilon = (0.5f / (1f + total / 20f)).coerceAtLeast(0.1f)
        if (Random.nextFloat() < epsilon) {
            val a = candidates.random()
            return a to (0.15f + 0.2f * min(1f, visits(context, a) / 10f))
        }
        val best = candidates.maxByOrNull { q(context, it) }!!
        val conf = min(1f, visits(context, best) / 10f) * (0.5f + 0.5f * q(context, best).coerceIn(0f, 1f))
        return best to conf.coerceAtLeast(0.2f)
    }

    @Synchronized
    fun observe(game: String, context: String, action: Int, reward: Float, nextContext: String, nextCandidates: List<Int>) {
        val old = q(context, action)
        val nextBest = nextCandidates.maxOfOrNull { q(nextContext, it) } ?: 0f
        val updated = old + ALPHA * (reward + GAMMA * nextBest - old)
        val v = QValue(game, context, action, updated, visits(context, action) + 1)
        table[key(context, action)] = v
        scope.launch {
            dao.upsertQ(v)
            dao.insertAction(ActionRecord(time = System.currentTimeMillis(), game = game, context = context, action = action, reward = reward))
            if (v.visits % 25 == 0) dao.trimActions()
        }
    }

    /** Scores the outcome of an action by comparing perception before and after it. */
    fun reward(before: Perception, after: Perception): Float {
        var r = -0.05f
        r += 0.3f * min(1f, after.motion * 8f)
        val b = before.variables["score"]?.filter { it.isDigit() }?.toLongOrNull()
        val a = after.variables["score"]?.filter { it.isDigit() }?.toLongOrNull()
        if (a != null && b != null && a > b) r += 0.6f
        when (after.screen) {
            ScreenState.VICTORY -> r += 1f
            ScreenState.GAME_OVER -> r -= 1f
            ScreenState.AD -> r -= 0.5f
            else -> {}
        }
        return r
    }
}
