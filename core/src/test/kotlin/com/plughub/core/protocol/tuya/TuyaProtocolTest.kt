package com.plughub.core.protocol.tuya

import com.plughub.core.protocol.tuya.TuyaVectors as V
import com.plughub.core.util.hexToBytes
import com.plughub.core.util.toHex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TuyaProtocolTest {
    private val key = "0123456789abcdef"
    private val localNonce = "0123456789abcdef".toByteArray()
    private val ctrl = """{"devId":"bf0123456789abcdefgh","uid":"bf0123456789abcdefgh","t":"1700000000","dps":{"1":true}}"""
    private val query = """{"gwId":"bf0123456789abcdefgh","devId":"bf0123456789abcdefgh","uid":"bf0123456789abcdefgh","t":"1700000000"}"""
    private val ctrl34 = """{"protocol":5,"t":1700000000,"data":{"dps":{"1":false}}}"""

    @Test fun v31_control_and_query_match_tinytuya() {
        val p = TuyaProtocol(TuyaVersion.V31, key)
        assertEquals(V.V31_CONTROL, p.encode(TuyaCmd.CONTROL, ctrl.toByteArray()).toHex())
        assertEquals(V.V31_QUERY, p.encode(TuyaCmd.DP_QUERY, query.toByteArray()).toHex())
    }

    @Test fun v31_control_round_trips_through_decoder() {
        val p = TuyaProtocol(TuyaVersion.V31, key)
        val msg = TuyaFrame.unpack(V.V31_CONTROL.hexToBytes(), null, hasRetcode = false)
        assertTrue(msg.integrityOk)
        assertEquals(ctrl, String(p.decodePayload(msg)))
    }

    @Test fun v33_frames_match_tinytuya() {
        val p = TuyaProtocol(TuyaVersion.V33, key)
        assertEquals(V.V33_CONTROL, p.encode(TuyaCmd.CONTROL, ctrl.toByteArray()).toHex())
        assertEquals(V.V33_QUERY, p.encode(TuyaCmd.DP_QUERY, query.toByteArray()).toHex())
    }

    @Test fun v33_decodes_device_status() {
        val p = TuyaProtocol(TuyaVersion.V33, key)
        val msg = p.unpack(V.V33_STATUS_FROM_DEVICE.hexToBytes())
        assertTrue("CRC should verify", msg.integrityOk)
        assertEquals(TuyaCmd.STATUS, msg.cmd)
        assertEquals(0, msg.retcode)
        assertEquals("""{"devId":"bf0123456789abcdefgh","dps":{"1":true,"19":1234,"20":2301}}""", String(p.decodePayload(msg)))
    }

    @Test fun crc_detects_corruption() {
        val bytes = V.V33_STATUS_FROM_DEVICE.hexToBytes()
        bytes[30] = (bytes[30].toInt() xor 1).toByte()
        val msg = TuyaFrame.unpack(bytes, null, hasRetcode = true)
        assertTrue(!msg.integrityOk)
    }

    @Test fun v34_negotiation_and_control_match_tinytuya() {
        val p = TuyaProtocol(TuyaVersion.V34, key)
        assertEquals(V.V34_NEG_START, p.negotiationStart(localNonce).toHex())
        val resp = p.unpack(V.V34_NEG_RESP_FROM_DEVICE.hexToBytes())
        assertTrue("HMAC should verify with the real key", resp.integrityOk)
        val finish = p.negotiationFinish(resp, localNonce)
        assertEquals(V.V34_NEG_FINISH, finish.toHex())
        assertEquals(V.V34_SESSION_KEY, p.sessionKey!!.toHex())
        assertEquals(V.V34_CONTROL_NEW, p.encode(TuyaCmd.CONTROL_NEW, ctrl34.toByteArray()).toHex())

        val status = p.unpack(V.V34_STATUS_FROM_DEVICE.hexToBytes())
        assertTrue(status.integrityOk)
        assertEquals("""{"protocol":4,"t":1700000001,"data":{"dps":{"1":false}}}""", String(p.decodePayload(status)))
    }

    @Test(expected = TuyaNegotiationException::class)
    fun v34_negotiation_rejects_wrong_key() {
        val p = TuyaProtocol(TuyaVersion.V34, "ffffffffffffffff")
        p.negotiationStart(localNonce)
        val resp = p.unpack(V.V34_NEG_RESP_FROM_DEVICE.hexToBytes())
        p.negotiationFinish(resp, localNonce)
    }

    @Test fun v35_negotiation_and_gcm_frames_match_tinytuya() {
        val p = TuyaProtocol(TuyaVersion.V35, key)
        val iv = "0123456789ab".toByteArray()
        // Step 1 with a fixed IV (tinytuya uses a random one at runtime).
        val start = TuyaFrame.pack6699(1, TuyaCmd.SESS_KEY_NEG_START, localNonce, key.toByteArray(), iv)
        assertEquals(V.V35_NEG_START, start.toHex())
        p.negotiationStart(localNonce)

        val resp = p.unpack(V.V35_NEG_RESP_FROM_DEVICE.hexToBytes())
        assertEquals(TuyaCmd.SESS_KEY_NEG_RESP, resp.cmd)
        assertEquals(0, resp.retcode)
        p.negotiationFinish(resp, localNonce)
        assertEquals(V.V35_SESSION_KEY, p.sessionKey!!.toHex())

        val control = TuyaFrame.pack6699(3, TuyaCmd.CONTROL_NEW, TuyaVersion.V35.versionHeader + ctrl34.toByteArray(), p.sessionKey!!, iv)
        assertEquals(V.V35_CONTROL_NEW, control.toHex())

        val status = p.unpack(V.V35_STATUS_FROM_DEVICE.hexToBytes())
        assertEquals("""{"protocol":4,"t":1700000001,"data":{"dps":{"1":false}}}""", String(p.decodePayload(status)))
    }

    @Test fun v35_finish_frame_matches() {
        val remote = "fedcba9876543210".toByteArray()
        val k = key.toByteArray()
        val finish = TuyaFrame.pack6699(2, TuyaCmd.SESS_KEY_NEG_FINISH, TuyaCrypto.hmacSha256(k, remote), k, "0123456789ab".toByteArray())
        assertEquals(V.V35_NEG_FINISH, finish.toHex())
    }

    @Test(expected = TuyaDecodeException::class)
    fun v35_wrong_key_fails_tag_check() {
        TuyaFrame.unpack(V.V35_NEG_RESP_FROM_DEVICE.hexToBytes(), "ffffffffffffffff".toByteArray())
    }

    @Test fun frame_lengths_are_computed_from_header() {
        val f55 = V.V33_STATUS_FROM_DEVICE.hexToBytes()
        assertEquals(f55.size, TuyaFrame.totalLength(f55.copyOf(16)))
        val f66 = V.V35_STATUS_FROM_DEVICE.hexToBytes()
        assertEquals(f66.size, TuyaFrame.totalLength(f66.copyOf(18)))
    }

    @Test fun udp_broadcasts_decode() {
        assertEquals(V.UDP_6667_DECODED, TuyaDiscoveryCodec.decode(V.UDP_6667.hexToBytes()))
        assertEquals(V.UDP_7000_DECODED, TuyaDiscoveryCodec.decode(V.UDP_7000.hexToBytes()))
    }

    @Test fun req_devinfo_matches() {
        val built = TuyaDiscoveryCodec.requestDevInfo("192.168.1.2", iv = "000000000000".toByteArray())
        assertArrayEquals(V.UDP_REQ_DEVINFO.hexToBytes(), built)
    }
}
