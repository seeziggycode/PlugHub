package com.plughub.core.control

import com.plughub.core.driver.PlugException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class CommandRunnerTest {
    @Test fun serialises_commands_per_device() = runBlocking {
        val r = CommandRunner()
        val inFlight = AtomicInteger(0)
        var maxSeen = 0
        (1..5).map {
            async {
                r.run("dev", "cmd") {
                    maxSeen = maxOf(maxSeen, inFlight.incrementAndGet())
                    delay(20)
                    inFlight.decrementAndGet()
                }
            }
        }.awaitAll()
        assertEquals(1, maxSeen)
    }

    @Test fun retries_offline_but_not_bad_key() = runBlocking {
        val r = CommandRunner()
        var calls = 0
        val v = r.run("a", "x", attempts = 3) { calls++; if (calls < 2) throw java.net.SocketTimeoutException() else 42 }
        assertEquals(42, v)
        assertEquals(2, calls)

        calls = 0
        try {
            r.run("b", "x", attempts = 3) { calls++; throw PlugException.BadKey("nope") }
            fail()
        } catch (_: PlugException.BadKey) {
        }
        assertEquals(1, calls)
    }

    @Test fun backs_off_polling_after_failures() = runBlocking {
        var now = 0L
        val r = CommandRunner(clock = { now })
        assertEquals(5_000, r.pollIntervalMs("d", 5_000))
        repeat(3) { runCatching { r.run("d", "poll", attempts = 1) { throw java.net.ConnectException() } } }
        assertEquals(40_000, r.pollIntervalMs("d", 5_000))
        repeat(10) { runCatching { r.run("d", "poll", attempts = 1) { throw java.net.ConnectException() } } }
        assertEquals(300_000, r.pollIntervalMs("d", 5_000))
        r.run("d", "ok") { }
        assertEquals(5_000, r.pollIntervalMs("d", 5_000))
        assertTrue(r.pollDue("d", 5_000, -10_000))
    }
}
