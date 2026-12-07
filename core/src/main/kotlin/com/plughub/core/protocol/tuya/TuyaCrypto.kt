package com.plughub.core.protocol.tuya

import com.plughub.core.util.md5
import java.security.SecureRandom
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Crypto primitives used by the Tuya local protocol (mirrors tinytuya's AESCipher). */
object TuyaCrypto {
    /** Key for UDP discovery broadcasts: md5("yGAdlopoPVldABfn"). */
    val UDP_KEY: ByteArray = md5("yGAdlopoPVldABfn".toByteArray())

    private val random = SecureRandom()

    fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    fun pkcs7Pad(data: ByteArray, block: Int = 16): ByteArray {
        val pad = block - data.size % block
        return data + ByteArray(pad) { pad.toByte() }
    }

    /** Removes PKCS#7 padding if it is valid; otherwise returns the data unchanged (tinytuya is lenient too). */
    fun pkcs7UnpadLenient(data: ByteArray): ByteArray {
        if (data.isEmpty()) return data
        val pad = data.last().toInt() and 0xff
        if (pad < 1 || pad > 16 || pad > data.size) return data
        for (i in data.size - pad until data.size) if ((data[i].toInt() and 0xff) != pad) return data
        return data.copyOf(data.size - pad)
    }

    fun ecbEncrypt(key: ByteArray, data: ByteArray, pad: Boolean = true): ByteArray {
        val c = Cipher.getInstance("AES/ECB/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return c.doFinal(if (pad) pkcs7Pad(data) else data)
    }

    fun ecbDecrypt(key: ByteArray, data: ByteArray, unpad: Boolean = true): ByteArray {
        require(data.size % 16 == 0) { "ciphertext length ${data.size} is not a multiple of 16" }
        val c = Cipher.getInstance("AES/ECB/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        val out = c.doFinal(data)
        return if (unpad) pkcs7UnpadLenient(out) else out
    }

    /** AES-GCM encrypt. Returns ciphertext || 16-byte tag. */
    fun gcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray, aad: ByteArray?): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        if (aad != null) c.updateAAD(aad)
        return c.doFinal(plaintext)
    }

    /** AES-GCM decrypt of ciphertext || tag; throws if the tag doesn't verify. */
    fun gcmDecrypt(key: ByteArray, iv: ByteArray, ciphertextAndTag: ByteArray, aad: ByteArray?): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        if (aad != null) c.updateAAD(aad)
        return c.doFinal(ciphertextAndTag)
    }

    /**
     * Raw AES-CTR keystream as used by GCM (counter starts at 2 for a 12-byte IV). Needed
     * for the v3.5 session key, which tinytuya derives from the GCM ciphertext without
     * its tag.
     */
    fun gcmCiphertextOnly(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray =
        gcmEncrypt(key, iv, plaintext, null).copyOf(plaintext.size)

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun crc32(data: ByteArray): Int = CRC32().apply { update(data) }.value.toInt()
}
