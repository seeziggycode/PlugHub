package com.plughub.core.protocol.tuya

import com.plughub.core.driver.PlugException
import com.plughub.core.net.Tcp
import com.plughub.core.net.Tcp.readExactly
import com.plughub.core.util.LogDir
import com.plughub.core.util.ProtocolLog
import com.plughub.core.util.Redactor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Socket
import java.net.SocketTimeoutException

/** A decoded frame plus its plain-text payload (usually JSON, may be empty). */
class TuyaFrameEvent(val index: Long, val msg: TuyaMessage, val text: String) {
    val cmd get() = msg.cmd
    val isClosed get() = msg.cmd == -1

    companion object {
        /** Sentinel emitted when the connection dies. */
        fun closed(index: Long) = TuyaFrameEvent(index, TuyaMessage(0, -1, null, ByteArray(0), false, 0), "")
    }
}

/**
 * One TCP connection to a Tuya device on port 6668. A single reader coroutine owns the
 * socket's input stream and publishes every frame to [frames]; requests subscribe
 * before they send so they cannot miss their reply. Unsolicited STATUS (cmd 8) frames
 * are how the device pushes changes.
 */
class TuyaSession(
    private val deviceId: String,
    private val host: String,
    private val port: Int,
    version: TuyaVersion,
    localKey: String,
    private val log: ProtocolLog,
) {
    val protocol = TuyaProtocol(version, localKey)
    private val secrets = listOf(localKey)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Mutex()
    private val requestLock = Mutex()
    private var socket: Socket? = null
    private var readerJob: Job? = null
    // replay lets a waiter that subscribes just after writing still see a fast reply;
    // waiters filter by [TuyaFrameEvent.index] so old frames are ignored.
    private val _frames = MutableSharedFlow<TuyaFrameEvent>(replay = 16, extraBufferCapacity = 64)
    private val counter = java.util.concurrent.atomic.AtomicLong(0)
    val frames: SharedFlow<TuyaFrameEvent> = _frames

    /** Set when the device answers DP_QUERY with "data unvalid" (22-char "device22" IDs). */
    @Volatile var device22: Boolean = false

    @Volatile var isOpen: Boolean = false
        private set

    @Volatile var lastActivity: Long = System.currentTimeMillis()
        private set

    suspend fun open() {
        if (isOpen) return
        val s = try {
            Tcp.connect(host, port, readTimeoutMs = 1000)
        } catch (e: Exception) {
            throw PlugException.Offline("Connect to $host:$port failed: $e", e)
        }
        socket = s
        isOpen = true
        log.log(deviceId, LogDir.INFO, "Connected to $host:$port (Tuya ${protocol.version.text})")
        readerJob = scope.launch { readLoop(s) }
        if (protocol.version.usesSessionKey) {
            try {
                negotiate()
            } catch (e: Exception) {
                close()
                throw when (e) {
                    is TuyaNegotiationException -> PlugException.BadKey(e.message ?: "negotiation failed")
                    is PlugException -> e
                    else -> PlugException.Offline("Session key negotiation failed: $e", e)
                }
            }
        }
    }

    private suspend fun negotiate() {
        val nonce = TuyaCrypto.randomBytes(16)
        val resp = sendAndAwait(protocol.negotiationStart(nonce), "SESS_KEY_NEG_START", setOf(TuyaCmd.SESS_KEY_NEG_RESP), 3000)
            // The TCP connection worked, so silence here almost always means the device
            // rejected our frame: wrong local key or wrong protocol version.
            ?: throw TuyaNegotiationException("No reply to session key negotiation (wrong local key or protocol version?)")
        val finish = protocol.negotiationFinish(resp.msg, nonce)
        write(finish, "SESS_KEY_NEG_FINISH")
        log.log(deviceId, LogDir.INFO, "Session key negotiated")
    }

    private suspend fun readLoop(s: Socket) {
        val input = s.getInputStream()
        try {
            while (scope.isActive && !s.isClosed) {
                // Wait (with a short timeout, so cancellation is noticed) for the first byte only,
                // then read the rest of the frame with a longer timeout so nothing is lost mid-frame.
                val b0 = try {
                    input.read()
                } catch (_: SocketTimeoutException) {
                    continue
                }
                if (b0 < 0) throw java.io.EOFException("closed by device")
                s.soTimeout = 3000
                val first4 = byteArrayOf(b0.toByte()) + input.readExactly(3)
                val headerLen = TuyaFrame.headerLength(first4)
                val header = first4 + input.readExactly(headerLen - 4)
                val total = TuyaFrame.totalLength(header)
                val frame = header + input.readExactly(total - headerLen)
                s.soTimeout = 1000
                lastActivity = System.currentTimeMillis()
                val msg = try {
                    protocol.unpack(frame)
                } catch (e: TuyaDecodeException) {
                    log.log(deviceId, LogDir.ERROR, "Undecodable frame: ${e.message}")
                    continue
                }
                if (!msg.integrityOk) log.log(deviceId, LogDir.ERROR, "Checksum mismatch on cmd ${msg.cmd} (wrong key or version?)")
                val text = if (msg.cmd == TuyaCmd.SESS_KEY_NEG_RESP) "" else try {
                    String(protocol.decodePayload(msg, device22))
                } catch (e: Exception) {
                    log.log(deviceId, LogDir.ERROR, "Payload decode failed: $e")
                    ""
                }
                log.log(deviceId, LogDir.IN, Redactor.redact("cmd=${msg.cmd} seq=${msg.seq} ret=${msg.retcode} $text", secrets))
                _frames.emit(TuyaFrameEvent(counter.incrementAndGet(), msg, text))
            }
        } catch (e: Exception) {
            if (isOpen) log.log(deviceId, LogDir.INFO, "Connection closed: ${e.javaClass.simpleName}")
        } finally {
            isOpen = false
            runCatching { s.close() }
            _frames.tryEmit(TuyaFrameEvent.closed(counter.incrementAndGet()))
        }
    }

    private suspend fun write(frame: ByteArray, label: String) = writeLock.withLock {
        val s = socket ?: throw PlugException.Offline("Not connected")
        withContext(Dispatchers.IO) {
            s.getOutputStream().write(frame)
            s.getOutputStream().flush()
        }
        lastActivity = System.currentTimeMillis()
    }

    private suspend fun sendAndAwait(frame: ByteArray, label: String, expect: Set<Int>, timeoutMs: Long): TuyaFrameEvent? {
        log.log(deviceId, LogDir.OUT, label)
        val mark = counter.get()
        write(frame, label)
        return awaitFrame(mark, timeoutMs) { it.cmd in expect }
    }

    /** Current position in the frame stream; pass to [awaitFrame] to see only newer frames. */
    fun mark(): Long = counter.get()

    /** Waits for a frame newer than [mark] matching [accept]. Null on timeout or when the connection closes. */
    suspend fun awaitFrame(mark: Long, timeoutMs: Long, accept: (TuyaFrameEvent) -> Boolean): TuyaFrameEvent? =
        withTimeoutOrNull(timeoutMs) {
            frames.first { it.index > mark && (it.isClosed || accept(it)) }
        }?.takeIf { !it.isClosed }

    /**
     * Sends [cmd] with JSON [json] and waits for the first newer frame matching [accept].
     * Returns null on timeout or when the connection closes.
     */
    suspend fun request(cmd: Int, json: String, timeoutMs: Long = 3000, accept: (TuyaFrameEvent) -> Boolean): TuyaFrameEvent? =
        requestLock.withLock {
            if (!isOpen) throw PlugException.Offline("Connection closed")
            log.log(deviceId, LogDir.OUT, Redactor.redact("cmd=$cmd $json", secrets))
            val mark = counter.get()
            write(protocol.encode(cmd, json.toByteArray()), "cmd=$cmd")
            awaitFrame(mark, timeoutMs, accept)
        }

    /** Fire-and-forget (heartbeat, UPDATEDPS). */
    suspend fun send(cmd: Int, json: String) = requestLock.withLock {
        if (!isOpen) throw PlugException.Offline("Connection closed")
        log.log(deviceId, LogDir.OUT, "cmd=$cmd $json")
        write(protocol.encode(cmd, json.toByteArray()), "cmd=$cmd")
    }

    fun close() {
        if (isOpen) log.log(deviceId, LogDir.INFO, "Closing connection")
        isOpen = false
        runCatching { socket?.close() }
        readerJob?.cancel()
        scope.cancel()
    }
}
