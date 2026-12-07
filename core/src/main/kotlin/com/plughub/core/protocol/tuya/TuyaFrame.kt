package com.plughub.core.protocol.tuya

import com.plughub.core.util.contentEqualsConstantTime
import com.plughub.core.util.readIntBE
import com.plughub.core.util.readUShortBE
import java.nio.ByteBuffer

/** Tuya command numbers (tinytuya core/command_types.py). */
object TuyaCmd {
    const val SESS_KEY_NEG_START = 3
    const val SESS_KEY_NEG_RESP = 4
    const val SESS_KEY_NEG_FINISH = 5
    const val CONTROL = 7
    const val STATUS = 8
    const val HEART_BEAT = 9
    const val DP_QUERY = 0x0a
    const val CONTROL_NEW = 0x0d
    const val DP_QUERY_NEW = 0x10
    const val UPDATEDPS = 0x12
    const val UDP_NEW = 0x13
    const val BROADCAST_LPV34 = 0x23
    const val REQ_DEVINFO = 0x25
    const val LAN_EXT_STREAM = 0x40

    /** Commands sent without the "3.x" + 12 zero-byte version header. */
    val NO_PROTOCOL_HEADER = setOf(
        DP_QUERY, DP_QUERY_NEW, UPDATEDPS, HEART_BEAT, SESS_KEY_NEG_START, SESS_KEY_NEG_RESP,
        SESS_KEY_NEG_FINISH, LAN_EXT_STREAM,
    )
}

/** A decoded frame. [payload] excludes retcode, CRC/HMAC/tag and suffix; for 6699 it is already decrypted. */
class TuyaMessage(
    val seq: Int,
    val cmd: Int,
    val retcode: Int?,
    val payload: ByteArray,
    val integrityOk: Boolean,
    val prefix: Int,
)

class TuyaDecodeException(msg: String) : Exception(msg)

/**
 * Wire framing. Two formats:
 *
 *  55AA (v3.1-3.4): prefix(4) seq(4) cmd(4) len(4) [retcode(4)] payload crc32(4)|hmac(32) suffix(4)
 *      len counts everything after the 16-byte header.
 *  6699 (v3.5):     prefix(4) 0(2) seq(4) cmd(4) len(4) iv(12) gcm(payload) tag(16) suffix(4)
 *      len counts iv+ciphertext+tag; header[4..18] is the GCM AAD.
 */
object TuyaFrame {
    const val PREFIX_55AA = 0x000055AA
    const val SUFFIX_55AA = 0x0000AA55
    const val PREFIX_6699 = 0x00006699
    const val SUFFIX_6699 = 0x00009966
    const val HEADER_55AA = 16
    const val HEADER_6699 = 18
    const val MAX_PAYLOAD = 2000 * 1024

    fun pack55aa(seq: Int, cmd: Int, payload: ByteArray, hmacKey: ByteArray? = null, retcode: Int? = null): ByteArray {
        val body = if (retcode != null) ByteBuffer.allocate(4).putInt(retcode).array() + payload else payload
        val endLen = if (hmacKey != null) 36 else 8
        val header = ByteBuffer.allocate(HEADER_55AA)
            .putInt(PREFIX_55AA).putInt(seq).putInt(cmd).putInt(body.size + endLen).array()
        val data = header + body
        val check = if (hmacKey != null) TuyaCrypto.hmacSha256(hmacKey, data)
        else ByteBuffer.allocate(4).putInt(TuyaCrypto.crc32(data)).array()
        return data + check + ByteBuffer.allocate(4).putInt(SUFFIX_55AA).array()
    }

    fun pack6699(
        seq: Int,
        cmd: Int,
        payload: ByteArray,
        key: ByteArray,
        iv: ByteArray = TuyaCrypto.randomBytes(12),
        retcode: Int? = null,
    ): ByteArray {
        require(iv.size == 12)
        val raw = if (retcode != null) ByteBuffer.allocate(4).putInt(retcode).array() + payload else payload
        val len = 12 + raw.size + 16
        val header = ByteBuffer.allocate(HEADER_6699)
            .putInt(PREFIX_6699).putShort(0).putInt(seq).putInt(cmd).putInt(len).array()
        val enc = TuyaCrypto.gcmEncrypt(key, iv, raw, header.copyOfRange(4, HEADER_6699))
        return header + iv + enc + ByteBuffer.allocate(4).putInt(SUFFIX_6699).array()
    }

    /** Header length needed before [totalLength] can be computed. */
    fun headerLength(firstFour: ByteArray): Int = when (firstFour.readIntBE(0)) {
        PREFIX_55AA -> HEADER_55AA
        PREFIX_6699 -> HEADER_6699
        else -> throw TuyaDecodeException("Bad prefix %08x".format(firstFour.readIntBE(0)))
    }

    /** Total frame length given its header. */
    fun totalLength(header: ByteArray): Int {
        return when (header.readIntBE(0)) {
            PREFIX_55AA -> {
                val len = header.readIntBE(12)
                if (len < 0 || len > MAX_PAYLOAD) throw TuyaDecodeException("Bad length $len")
                HEADER_55AA + len
            }
            PREFIX_6699 -> {
                val len = header.readIntBE(14)
                if (len < 0 || len > MAX_PAYLOAD) throw TuyaDecodeException("Bad length $len")
                HEADER_6699 + len + 4
            }
            else -> throw TuyaDecodeException("Bad prefix")
        }
    }

    /**
     * Unpacks one frame.
     * @param key HMAC key (55AA v3.4) or GCM key (6699). Null means CRC32 for 55AA.
     * @param hasRetcode true for frames sent by a device (they carry a 4-byte return
     *   code), false for frames sent by a client; null = guess (used for v3.5 UDP).
     */
    fun unpack(data: ByteArray, key: ByteArray?, hasRetcode: Boolean? = true): TuyaMessage {
        if (data.size < HEADER_55AA) throw TuyaDecodeException("Frame too short")
        val prefix = data.readIntBE(0)
        return when (prefix) {
            PREFIX_55AA -> unpack55aa(data, key, hasRetcode != false)
            PREFIX_6699 -> unpack6699(data, key ?: throw TuyaDecodeException("6699 frame needs a key"), hasRetcode)
            else -> throw TuyaDecodeException("Bad prefix %08x".format(prefix))
        }
    }

    private fun unpack55aa(data: ByteArray, hmacKey: ByteArray?, hasRetcode: Boolean): TuyaMessage {
        val seq = data.readIntBE(4)
        val cmd = data.readIntBE(8)
        val len = data.readIntBE(12)
        val total = HEADER_55AA + len
        if (data.size < total) throw TuyaDecodeException("Need $total bytes, have ${data.size}")
        val endLen = if (hmacKey != null) 36 else 8
        val retLen = if (hasRetcode) 4 else 0
        if (len < endLen + retLen) throw TuyaDecodeException("Frame too short for its trailer")
        val signed = data.copyOfRange(0, total - endLen)
        val check = data.copyOfRange(total - endLen, total - 4)
        val ok = if (hmacKey != null) TuyaCrypto.hmacSha256(hmacKey, signed).contentEqualsConstantTime(check)
        else ByteBuffer.allocate(4).putInt(TuyaCrypto.crc32(signed)).array().contentEquals(check)
        val retcode = if (hasRetcode) data.readIntBE(HEADER_55AA) else null
        val payload = data.copyOfRange(HEADER_55AA + retLen, total - endLen)
        return TuyaMessage(seq, cmd, retcode, payload, ok, PREFIX_55AA)
    }

    private fun unpack6699(data: ByteArray, key: ByteArray, hasRetcode: Boolean?): TuyaMessage {
        if (data.size < HEADER_6699) throw TuyaDecodeException("Frame too short")
        if (data.readUShortBE(4) != 0) { /* reserved, tinytuya ignores it */ }
        val seq = data.readIntBE(6)
        val cmd = data.readIntBE(10)
        val len = data.readIntBE(14)
        val total = HEADER_6699 + len + 4
        if (data.size < total || len < 28) throw TuyaDecodeException("Need $total bytes, have ${data.size}")
        val iv = data.copyOfRange(HEADER_6699, HEADER_6699 + 12)
        val ctAndTag = data.copyOfRange(HEADER_6699 + 12, HEADER_6699 + len)
        val aad = data.copyOfRange(4, HEADER_6699)
        val plain = try {
            TuyaCrypto.gcmDecrypt(key, iv, ctAndTag, aad)
        } catch (e: Exception) {
            throw TuyaDecodeException("GCM tag check failed (wrong key?)")
        }
        val stripRetcode = when (hasRetcode) {
            true -> plain.size >= 4
            false -> false
            null -> plain.size > 4 && plain[0] != '{'.code.toByte() && plain[4] == '{'.code.toByte()
        }
        val retcode = if (stripRetcode) plain.readIntBE(0) else null
        val payload = if (stripRetcode) plain.copyOfRange(4, plain.size) else plain
        return TuyaMessage(seq, cmd, retcode, payload, true, PREFIX_6699)
    }
}
