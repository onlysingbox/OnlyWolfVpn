package ir.onlywolf.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * Real-traffic probe through a local SOCKS5 proxy.
 *
 * Any HTTP response at all (even 403/404) proves bytes crossed the
 * tunnel: a WARP exit geolocated in Iran (loc=IR, warp=on) can get
 * 403 from cloudflare.com/google while the tunnel is perfectly
 * healthy, and the old 200..399-only check then killed a validated
 * WireGuard tunnel (exit code 143 = our own SIGTERM). Plain-HTTP
 * endpoints are included because some exits/networks break the
 * HTTPS probes while carrying traffic fine.
 */
object SocksProbe {
    private val URLS = listOf(
        "https://www.cloudflare.com/cdn-cgi/trace",
        "https://cp.cloudflare.com/generate_204",
        "http://connectivitycheck.gstatic.com/generate_204",
        "http://neverssl.com/",
        "https://www.google.com/generate_204",
    )

    suspend fun probe(socksPort: Int, timeoutMs: Int = 10_000): Long? =
        withContext(Dispatchers.IO) {
            for (url in URLS) {
                probeUrl(socksPort, url, minOf(timeoutMs, 4_000))?.let { return@withContext it }
            }
            null
        }

    private fun probeUrl(socksPort: Int, url: String, timeoutMs: Int): Long? {
        val start = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        return try {
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
            conn = URL(url).openConnection(proxy) as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "OnlyWolfVpn/0.1")
            val code = conn.responseCode
            runCatching {
                (if (code in 200..399) conn.inputStream else conn.errorStream)
                    ?.use { it.read(ByteArray(512)) }
            }
            // 407 would mean the proxy itself demands auth (not our
            // local cores); anything else is a real server answer.
            if (code > 0 && code != 407) System.currentTimeMillis() - start else null
        } catch (e: Exception) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
