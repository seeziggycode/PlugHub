package com.plughub.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

object Tcp {
    const val CONNECT_TIMEOUT_MS = 2500
    const val READ_TIMEOUT_MS = 3000

    suspend fun connect(host: String, port: Int, connectTimeoutMs: Int = CONNECT_TIMEOUT_MS, readTimeoutMs: Int = READ_TIMEOUT_MS): Socket =
        withContext(Dispatchers.IO) {
            val s = Socket()
            try {
                s.tcpNoDelay = true
                s.soTimeout = readTimeoutMs
                s.connect(InetSocketAddress(host, port), connectTimeoutMs)
                s
            } catch (e: Exception) {
                runCatching { s.close() }
                throw e
            }
        }

    /** True if [port] accepts a TCP connection within [timeoutMs]. */
    suspend fun isOpen(host: String, port: Int, timeoutMs: Int): Boolean = withContext(Dispatchers.IO) {
        runCatching { Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs); true } }.getOrDefault(false)
    }

    fun InputStream.readExactly(n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = read(out, off, n - off)
            if (r < 0) throw java.io.EOFException("Connection closed after $off of $n bytes")
            off += r
        }
        return out
    }
}
