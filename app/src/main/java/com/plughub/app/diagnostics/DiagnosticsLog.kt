package com.plughub.app.diagnostics

import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import com.plughub.core.util.Redactor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class LogLine(val time: Long, val deviceId: String?, val dir: LogDir, val text: String) {
    fun format(): String = "${FMT.get()!!.format(Date(time))} ${dir.arrow} $text"

    companion object {
        private val FMT = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    }
}

/**
 * In-memory raw protocol log, per device (last 300 lines each, plus a global log). Every
 * line is redacted on the way in, using the secrets of the device it belongs to, so a
 * copied log never contains keys or passwords. Nothing is written to disk.
 */
@Singleton
class DiagnosticsLog @Inject constructor() : ProtocolLog {
    private val perDevice = ConcurrentHashMap<String, ArrayDeque<LogLine>>()
    private val global = ArrayDeque<LogLine>()
    private val secrets = ConcurrentHashMap<String, List<String>>()
    private val _version = MutableStateFlow(0L)
    /** Bumps on every new line, so UIs can refresh. */
    val version: StateFlow<Long> = _version.asStateFlow()

    fun registerSecrets(deviceId: String, values: List<String>) {
        secrets[deviceId] = values
    }

    override fun log(deviceId: String?, dir: LogDir, message: String) {
        val allSecrets = if (deviceId != null) secrets[deviceId].orEmpty() else secrets.values.flatten()
        val line = LogLine(System.currentTimeMillis(), deviceId, dir, Redactor.redact(message, allSecrets).take(4000))
        if (deviceId != null) {
            val q = perDevice.getOrPut(deviceId) { ArrayDeque() }
            synchronized(q) { q.addLast(line); while (q.size > 300) q.removeFirst() }
        }
        synchronized(global) { global.addLast(line); while (global.size > 500) global.removeFirst() }
        _version.value = _version.value + 1
    }

    fun linesFor(deviceId: String?): List<LogLine> =
        if (deviceId == null) synchronized(global) { global.toList() }
        else perDevice[deviceId]?.let { synchronized(it) { it.toList() } } ?: emptyList()

    fun clear(deviceId: String) { perDevice.remove(deviceId); _version.value = _version.value + 1 }
}
