package com.crowncheats.app.core

import com.crowncheats.app.data.CrownDao
import com.crowncheats.app.data.LogEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class ActivityLogger(private val dao: CrownDao) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs
    private var writes = 0

    init {
        scope.launch { _logs.value = dao.recentLogs() }
    }

    fun log(message: String, level: String = "INFO") {
        val e = LogEntry(time = System.currentTimeMillis(), level = level, message = message)
        _logs.value = (listOf(e) + _logs.value).take(200)
        scope.launch {
            dao.insertLog(e)
            if (++writes % 50 == 0) dao.trimLogs()
        }
    }
}
