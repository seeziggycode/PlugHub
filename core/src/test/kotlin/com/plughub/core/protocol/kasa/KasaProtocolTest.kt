package com.plughub.core.protocol.kasa

import com.plughub.core.protocol.kasa.KasaVectors as V
import com.plughub.core.util.hexToBytes
import com.plughub.core.util.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KasaProtocolTest {
    @Test fun xor_matches_python_kasa() {
        assertEquals(V.XOR_QUERY_TCP, KasaXor.encrypt("""{"system":{"get_sysinfo":{}}}""").toHex())
        assertEquals(V.XOR_RESP_PLAIN, KasaXor.decrypt(V.XOR_RESP_CIPHER.hexToBytes()))
    }

    @Test fun xor_well_known_udp_vector() {
        // The widely published UDP discovery packet for get_sysinfo.
        assertEquals("d0f281f88bff9af7d5ef94b6d1b4c09fec95e68fe187e8caf08bf68bf6",
            KasaXor.encrypt("""{"system":{"get_sysinfo":{}}}""", withLengthPrefix = false).toHex())
    }

    @Test fun klap_auth_hashes() {
        assertEquals(V.AUTH_V1, KlapAuth.authHash(KlapVersion.V1, "user@example.com", "hunter2").toHex())
        assertEquals(V.AUTH_V2, KlapAuth.authHash(KlapVersion.V2, "user@example.com", "hunter2").toHex())
        assertEquals(V.KASA_DEFAULT_V2, KlapAuth.authHash(KlapVersion.V2, "kasa@tp-link.net", "kasaSetup").toHex())
    }

    @Test fun klap_handshake_hashes() {
        val ls = V.LOCAL_SEED.hexToBytes(); val rs = V.REMOTE_SEED.hexToBytes()
        val a2 = V.AUTH_V2.hexToBytes(); val a1 = V.AUTH_V1.hexToBytes()
        assertEquals(V.HS1_V2, KlapAuth.handshake1Hash(KlapVersion.V2, ls, rs, a2).toHex())
        assertEquals(V.HS2_V2, KlapAuth.handshake2Hash(KlapVersion.V2, ls, rs, a2).toHex())
        assertEquals(V.HS1_V1, KlapAuth.handshake1Hash(KlapVersion.V1, ls, rs, a1).toHex())
        assertEquals(V.HS2_V1, KlapAuth.handshake2Hash(KlapVersion.V1, ls, rs, a1).toHex())
    }

    @Test fun klap_session_encrypt_and_decrypt() {
        val ls = V.LOCAL_SEED.hexToBytes(); val rs = V.REMOTE_SEED.hexToBytes(); val a2 = V.AUTH_V2.hexToBytes()
        val s = KlapEncryptionSession(ls, rs, a2)
        val (payload, seq) = s.encrypt(V.KLAP_MSG.toByteArray())
        assertEquals(V.KLAP_SEQ, seq)
        assertEquals(V.KLAP_PAYLOAD, payload.toHex())
        assertTrue(s.isSigned(payload, seq))

        val reader = KlapEncryptionSession(ls, rs, a2)
        val resp = V.KLAP_RESP_PAYLOAD.hexToBytes()
        assertTrue(reader.isSigned(resp, V.KLAP_SEQ))
        assertEquals(V.KLAP_RESP_PLAIN, String(reader.decrypt(resp, V.KLAP_SEQ)))
    }

    @Test fun schedule_weekday_mapping() {
        val wday = listOf(true, true, false, false, false, false, true) // Sun, Mon, Sat
        assertEquals(setOf(7, 1, 6), KasaDriver.wdayToIso(wday))
        assertEquals(wday, KasaDriver.isoToWday(setOf(7, 1, 6)))
    }
}
