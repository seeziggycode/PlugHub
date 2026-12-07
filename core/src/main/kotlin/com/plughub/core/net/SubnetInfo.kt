package com.plughub.core.net

import java.net.Inet4Address
import java.net.InetAddress

/** The phone's IPv4 network, e.g. 192.168.1.23/24. */
data class SubnetInfo(val address: Inet4Address, val prefixLength: Int) {
    private val addrInt: Int get() = address.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xff) }
    private val mask: Int get() = if (prefixLength == 0) 0 else -1 shl (32 - prefixLength)

    val broadcast: InetAddress
        get() = intToAddress((addrInt and mask) or mask.inv())

    /**
     * Hosts to sweep. Large subnets are clamped to the phone's own /24 so a sweep stays
     * gentle and quick.
     */
    fun sweepHosts(): List<String> {
        val effectivePrefix = prefixLength.coerceAtLeast(24)
        val m = -1 shl (32 - effectivePrefix)
        val network = addrInt and m
        val count = (1 shl (32 - effectivePrefix)) - 2
        val self = addrInt
        return (1..count).map { network + it }.filter { it != self }.map { intToAddress(it).hostAddress }
    }

    companion object {
        fun intToAddress(v: Int): InetAddress = InetAddress.getByAddress(
            byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()),
        )

        fun parse(cidr: String): SubnetInfo {
            val (ip, prefix) = cidr.split("/")
            return SubnetInfo(InetAddress.getByName(ip) as Inet4Address, prefix.toInt())
        }
    }
}
