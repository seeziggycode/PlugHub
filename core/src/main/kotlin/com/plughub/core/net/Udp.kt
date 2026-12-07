package com.plughub.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

data class Datagram(val from: InetAddress, val fromPort: Int, val data: ByteArray)

object Udp {
    /**
     * Listens on [port] (SO_REUSEADDR, so several apps/listeners can share it) for
     * [durationMs], emitting every datagram. Used for Tuya broadcasts on 6666/6667/7000.
     */
    fun listen(port: Int, durationMs: Long): Flow<Datagram> = channelFlow {
        val socket = DatagramSocket(null).apply {
            reuseAddress = true
            broadcast = true
            soTimeout = 500
            bind(InetSocketAddress(port))
        }
        val deadline = System.currentTimeMillis() + durationMs
        val job = launch(Dispatchers.IO) {
            val buf = ByteArray(4096)
            while (currentCoroutineContext().isActive && System.currentTimeMillis() < deadline) {
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(pkt)
                    send(Datagram(pkt.address, pkt.port, pkt.data.copyOf(pkt.length)))
                } catch (_: SocketTimeoutException) {
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
            socket.close()
            this@channelFlow.channel.close()
        }
        awaitClose { job.cancel(); socket.close() }
    }.flowOn(Dispatchers.IO)

    /**
     * Sends [payload] to [target]:[port] (repeating [repeats] times), then collects
     * replies on the same socket for [durationMs].
     */
    fun query(
        target: InetAddress,
        port: Int,
        payload: ByteArray,
        durationMs: Long,
        repeats: Int = 3,
        extraPayloads: List<Pair<Int, ByteArray>> = emptyList(),
    ): Flow<Datagram> = channelFlow {
        val socket = DatagramSocket().apply { broadcast = true; soTimeout = 300 }
        val deadline = System.currentTimeMillis() + durationMs
        val job = launch(Dispatchers.IO) {
            val sendEvery = (durationMs / (repeats + 1)).coerceAtLeast(300)
            var nextSend = 0L
            var sent = 0
            val buf = ByteArray(8192)
            while (currentCoroutineContext().isActive && System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (sent < repeats && now >= nextSend) {
                    runCatching { socket.send(DatagramPacket(payload, payload.size, target, port)) }
                    for ((p, data) in extraPayloads) runCatching { socket.send(DatagramPacket(data, data.size, target, p)) }
                    sent++
                    nextSend = now + sendEvery
                }
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(pkt)
                    send(Datagram(pkt.address, pkt.port, pkt.data.copyOf(pkt.length)))
                } catch (_: SocketTimeoutException) {
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
            socket.close()
            this@channelFlow.channel.close()
        }
        awaitClose { job.cancel(); socket.close() }
    }.flowOn(Dispatchers.IO)

    /** One request, first reply wins. */
    suspend fun request(host: String, port: Int, payload: ByteArray, timeoutMs: Int = 2000): ByteArray =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            DatagramSocket().use { s ->
                s.soTimeout = timeoutMs
                val addr = InetAddress.getByName(host)
                s.send(DatagramPacket(payload, payload.size, addr, port))
                val buf = ByteArray(8192)
                val pkt = DatagramPacket(buf, buf.size)
                s.receive(pkt)
                pkt.data.copyOf(pkt.length)
            }
        }
}
