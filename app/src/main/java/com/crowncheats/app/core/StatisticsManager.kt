package com.crowncheats.app.core

import com.crowncheats.app.data.CrownDao
import com.crowncheats.app.data.StatEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class Stats(
    val playTimeSec: Long = 0,
    val adsDetected: Long = 0,
    val adsDismissed: Long = 0,
    val actions: Long = 0,
)

/** Lifetime statistics persisted in Room. */
class StatisticsManager(private val dao: CrownDao) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats

    init {
        val m = dao.allStats().associate { it.key to it.value }
        _stats.value = Stats(m["play"] ?: 0, m["adsDetected"] ?: 0, m["adsDismissed"] ?: 0, m["actions"] ?: 0)
    }

    private fun persist(key: String, v: Long) = scope.launch { dao.upsertStat(StatEntry(key, v)) }

    fun addPlayTime(sec: Long) {
        _stats.value = _stats.value.copy(playTimeSec = _stats.value.playTimeSec + sec)
        persist("play", _stats.value.playTimeSec)
    }

    fun adDetected() {
        _stats.value = _stats.value.copy(adsDetected = _stats.value.adsDetected + 1)
        persist("adsDetected", _stats.value.adsDetected)
    }

    fun adDismissed() {
        _stats.value = _stats.value.copy(adsDismissed = _stats.value.adsDismissed + 1)
        persist("adsDismissed", _stats.value.adsDismissed)
    }

    fun action() {
        _stats.value = _stats.value.copy(actions = _stats.value.actions + 1)
        persist("actions", _stats.value.actions)
    }
}
