package com.plughub.core.net

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import java.net.InetAddress

data class SsdpResponse(val from: String, val headers: Map<String, String>) {
    val location: String? get() = headers["location"]
    val st: String? get() = headers["st"]
    val usn: String? get() = headers["usn"]
    val server: String? get() = headers["server"]
}

/** Simple SSDP M-SEARCH client (UPnP discovery on 239.255.255.250:1900). */
object Ssdp {
    private val group: InetAddress by lazy { InetAddress.getByName("239.255.255.250") }

    fun search(st: String, durationMs: Long): Flow<SsdpResponse> {
        val msg = buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: 239.255.255.250:1900\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: 2\r\n")
            append("ST: $st\r\n")
            append("\r\n")
        }.toByteArray()
        return Udp.query(group, 1900, msg, durationMs, repeats = 3).mapNotNull { parse(it.from.hostAddress, String(it.data)) }
    }

    fun parse(from: String, text: String): SsdpResponse? {
        val lines = text.split("\r\n", "\n")
        if (lines.isEmpty() || !lines[0].startsWith("HTTP/1.1 200")) return null
        val headers = lines.drop(1).mapNotNull { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) null else line.substring(0, idx).trim().lowercase() to line.substring(idx + 1).trim()
        }.toMap()
        return SsdpResponse(from, headers)
    }
}
