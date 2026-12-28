package ir.onlywolf.vpn

import ir.onlywolf.vpn.core.EndpointParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EndpointParserTest {
    // Exact lines from Omid's WireGuard log screenshot (2026-12-28).
    private val wgLog = listOf(
        "[wg] no valid data from peer 188.114.97.1:4500 in 11.116657001s; tunnel considered dead",
        "retrying last known-good WireGuard endpoint 188.114.97.1:4500 before rescanning",
        "[+] using cloudflare edge 188.114.97.1:4500",
        "[*] validating WireGuard tunnel with 188.114.97.1:4500 (handshake + data-plane) before serving socks5...",
        "[+] wireguard tunnel validated (end-to-end data confirmed); serving socks5",
        "[+] socks5 server listening on 127.0.0.1:1819",
        "[+] wireguard exit: 104.28.214.167, IR via FRA, 306ms to cloudflare, warp on",
    )

    @Test fun wgValidatedEndpoint() {
        assertEquals("188.114.97.1:4500", EndpointParser.validatedEndpoint(wgLog, "wg"))
    }

    @Test fun wgNotValidatedYet() {
        assertNull(EndpointParser.validatedEndpoint(wgLog.take(4), "wg"))
    }

    @Test fun masqueValidatedEndpoint() {
        val log = listOf(
            "[outer] MASQUE transport: HTTP/2 (TCP) to 162.159.198.2:443 (inner mtu 1500)",
            "[h2] connecting tcp to 162.159.198.2:443",
            "[h2] connect-ip status: 200",
            "[h2] tunnel validated (end-to-end data confirmed); exposing socks5",
            "[+] socks5 server listening on 127.0.0.1:1821",
        )
        assertEquals("162.159.198.2:443", EndpointParser.validatedEndpoint(log, "masque"))
    }
}
