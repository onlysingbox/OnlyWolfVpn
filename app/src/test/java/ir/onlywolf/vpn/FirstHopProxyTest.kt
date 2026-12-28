package ir.onlywolf.vpn

import ir.onlywolf.vpn.core.FirstHopProxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirstHopProxyTest {
    @Test fun plainHost() {
        assertEquals("1.2.3.4" to null, FirstHopProxy.normalizeHost("1.2.3.4"))
    }
    @Test fun schemeUserinfoPathAndPort() {
        assertEquals(
            "proxy.example.com" to 8080,
            FirstHopProxy.normalizeHost("http://user:pass@proxy.example.com:8080/path"))
    }
    @Test fun hostWithEmbeddedPort() {
        assertEquals("1.2.3.4" to 1080, FirstHopProxy.normalizeHost("1.2.3.4:1080"))
    }
    @Test fun ipv6Bracket() {
        assertEquals("::1" to 1080, FirstHopProxy.normalizeHost("[::1]:1080"))
    }
    @Test fun persianDigitsPort() {
        assertEquals(1080, FirstHopProxy.normalizePort("۱۰۸۰"))
        assertNull(FirstHopProxy.normalizePort(""))
    }
}
