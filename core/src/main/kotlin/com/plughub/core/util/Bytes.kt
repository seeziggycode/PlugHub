package com.plughub.core.util

import java.nio.ByteBuffer
import java.security.MessageDigest

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

fun String.hexToBytes(): ByteArray {
    val clean = filter { !it.isWhitespace() }
    require(clean.length % 2 == 0) { "odd hex length" }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)
fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)
fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

fun Int.toBytesBE(): ByteArray = ByteBuffer.allocate(4).putInt(this).array()
fun ByteArray.readIntBE(offset: Int): Int = ByteBuffer.wrap(this, offset, 4).int
fun ByteArray.readUShortBE(offset: Int): Int = ((this[offset].toInt() and 0xff) shl 8) or (this[offset + 1].toInt() and 0xff)

/** Constant-time comparison. */
fun ByteArray.contentEqualsConstantTime(other: ByteArray): Boolean = MessageDigest.isEqual(this, other)
