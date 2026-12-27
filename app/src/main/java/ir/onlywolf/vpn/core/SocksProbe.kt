package ir.onlywolf.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * Real-traffic probe through a local SOCKS5 proxy. Returns elapsed ms on
 * success, null on any failure. This is the gate between connection stages:
 * a core counts as "connected" only when this succeeds through it.
 */
object SocksProbe {
    private const val TRACE_URL = "https://www.cloudflare.com/cdn-cgi/trace"
    private const val GEN204_URL = "https://www.google.com/generate_204"

    suspend fun probe(socksPort: Int, timeoutMs: Int = 10_000): Long? =
        withContext(Dispatchers.IO) {
            probeUrl(socksPort, TRACE_URL, timeoutMs)
                ?: probeUrl(socksPort, GEN204_URL, timeoutMs)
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
            // Drain a little so the transfer really happens.
            runCatching { conn.inputStream.use { it.read(ByteArray(512)) } }
            if (code in 200..399) System.currentTimeMillis() - start else null
        } catch (e: Exception) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
