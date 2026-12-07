package com.plughub.core.protocol.kasa

import java.nio.ByteBuffer

/**
 * The legacy TP-Link Smart Home "encryption": an autokey XOR starting at 171.
 * TCP frames carry a 4-byte big-endian length prefix; UDP datagrams don't.
 * Reference: python-kasa XorEncryption.
 */
object KasaXor {
    private const val INITIAL_KEY = 171

    fun encrypt(plain: String, withLengthPrefix: Boolean = true): ByteArray {
        val data = plain.toByteArray(Charsets.UTF_8)
        var key = INITIAL_KEY
        val out = ByteArray(data.size)
        for (i in data.indices) {
            key = key xor (data[i].toInt() and 0xff)
            out[i] = key.toByte()
        }
        return if (withLengthPrefix) ByteBuffer.allocate(4).putInt(out.size).array() + out else out
    }

    fun decrypt(cipher: ByteArray): String {
        var key = INITIAL_KEY
        val out = ByteArray(cipher.size)
        for (i in cipher.indices) {
            val c = cipher[i].toInt() and 0xff
            out[i] = (key xor c).toByte()
            key = c
        }
        return String(out, Charsets.UTF_8)
    }
}
