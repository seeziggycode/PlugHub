package com.plughub.core.net

import com.plughub.core.util.Redactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetTest {
    @Test fun digest_sha256_matches_rfc7616_example() {
        val a = DigestAuthenticator("Mufasa", "Circle of Life")
        val params = DigestAuthenticator.parseChallenge(
            "Digest realm=\"http-auth@example.org\", qop=\"auth, auth-int\", algorithm=SHA-256, " +
                "nonce=\"7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v\", opaque=\"FQhe/qaU925kfnzjCev0ciny7QMkPqMAFRtzCUYo5tdS\"",
        )
        val h = a.buildHeader(params, "GET", "/dir/index.html", cnonceOverride = "f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ")!!
        assertTrue(h, h.contains("response=\"753927fa0e85d155564e2e272a28d1802ca10daf4496794697cf8db5856cb6c1\""))
    }

    @Test fun digest_md5_matches_rfc7616_example() {
        val a = DigestAuthenticator("Mufasa", "Circle of Life")
        val params = DigestAuthenticator.parseChallenge(
            "Digest realm=\"http-auth@example.org\", qop=\"auth, auth-int\", algorithm=MD5, " +
                "nonce=\"7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v\", opaque=\"FQhe/qaU925kfnzjCev0ciny7QMkPqMAFRtzCUYo5tdS\"",
        )
        val h = a.buildHeader(params, "GET", "/dir/index.html", cnonceOverride = "f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ")!!
        assertTrue(h, h.contains("response=\"8ca523f5e9506fed4657c9700eebdbec\""))
    }

    @Test fun subnet_sweep_is_clamped_and_skips_self() {
        val s = SubnetInfo.parse("192.168.1.23/24")
        val hosts = s.sweepHosts()
        assertEquals(253, hosts.size)
        assertFalse("192.168.1.23" in hosts)
        assertEquals("192.168.1.255", s.broadcast.hostAddress)
        assertEquals(253, SubnetInfo.parse("10.0.5.9/16").sweepHosts().size)
    }

    @Test fun redactor_hides_secrets() {
        val out = Redactor.redact("""{"local_key":"abcdef0123456789","password":"pw","x":"1"} user=a&password=hunter2 KEY abcdef0123456789""", listOf("abcdef0123456789"))
        assertFalse(out.contains("abcdef0123456789"))
        assertFalse(out.contains("hunter2"))
        assertTrue(out.contains("\"x\":\"1\""))
    }

    @Test fun ssdp_parse() {
        val r = Ssdp.parse("192.168.1.9", "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.9:49153/setup.xml\r\nST: urn:Belkin:device:controllee:1\r\n\r\n")!!
        assertEquals("http://192.168.1.9:49153/setup.xml", r.location)
    }
}
