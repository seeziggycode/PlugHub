package com.plughub.core.control

import com.plughub.core.driver.PlugException
import com.plughub.core.driver.asPlugException
import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Serialises every command per device (many plugs accept a single connection), retries
 * transient failures with a short backoff, and tracks consecutive failures so polling
 * can back off on offline devices.
 */
class CommandRunner(
    private val log: ProtocolLog = ProtocolLog.NONE,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val health = ConcurrentHashMap<String, Health>()

    data class Health(val consecutiveFailures: Int = 0, val lastFailureAt: Long = 0, val lastSuccessAt: Long = 0)

    fun health(deviceId: String): Health = health[deviceId] ?: Health()

    /**
     * Runs [block] under the device's lock. Offline-type failures are retried up to
     * [attempts] times; key/login/unsupported failures are not, since retrying can't help.
     */
    suspend fun <T> run(
        deviceId: String,
        label: String,
        attempts: Int = 2,
        timeoutMs: Long = 9_000,
        block: suspend () -> T,
    ): T = locks.getOrPut(deviceId) { Mutex() }.withLock {
        var last: PlugException? = null
        for (attempt in 1..attempts) {
            try {
                val r = withTimeout(timeoutMs) { block() }
                health[deviceId] = health(deviceId).copy(consecutiveFailures = 0, lastSuccessAt = clock())
                return@withLock r
            } catch (e: TimeoutCancellationException) {
                last = PlugException.Offline("$label timed out after ${timeoutMs}ms", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                last = e.asPlugException()
            }
            val err = last!!
            log.log(deviceId, LogDir.ERROR, "$label failed (attempt $attempt/$attempts): ${err.message}")
            if (!isRetryable(err)) break
            if (attempt < attempts) delay(300L * attempt)
        }
        val h = health(deviceId)
        health[deviceId] = h.copy(consecutiveFailures = h.consecutiveFailures + 1, lastFailureAt = clock())
        throw last!!
    }

    /** Poll interval for a device given its recent failures: base, then doubling up to 5 minutes. */
    fun pollIntervalMs(deviceId: String, baseMs: Long): Long {
        val f = health(deviceId).consecutiveFailures
        if (f == 0) return baseMs
        return min(baseMs shl min(f, 6), 5 * 60_000L)
    }

    /** True when a poll is due, honouring the backoff. */
    fun pollDue(deviceId: String, baseMs: Long, lastPollAt: Long): Boolean =
        clock() - lastPollAt >= pollIntervalMs(deviceId, baseMs)

    companion object {
        fun isRetryable(e: PlugException) = e is PlugException.Offline || e is PlugException.Protocol
    }
}
