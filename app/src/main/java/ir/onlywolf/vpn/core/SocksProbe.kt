package ir.onlywolf.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Real-traffic probe through a local SOCKS5 proxy.
 *
 * Raw SOCKS5 with the destination as a DOMAIN name (ATYP=3): DNS
 * happens inside the tunnel, exactly like the output engines do,
 * so filtered local DNS cannot make a healthy tunnel look dead.
 *
 * HTTPS targets first: build 192 probed plain HTTP only, and
 * Psiphon/Tor/Xray exits that block or intercept port 80 then
 * looked dead even when the engine itself had connected through
 * Aether (Omid 2027-01-01: Aether connects on Irancell and MCI,
 * Psiphon/Tor/Xray through it do not). A TLS handshake plus any
 * HTTP answer proves bytes crossed; plain HTTP stays as fallback
 * for exits that break the HTTPS probes.
 */
object SocksProbe {
    private data class Target(val host: String, val path: String, val tls: Boolean)

    private val TARGETS = listOf(
        Target("www.cloudflare.com", "/cdn-cgi/trace", tls = true),
        Target("cp.cloudflare.com", "/generate_204", tls = true),
        Target("www.google.com", "/generate_204", tls = true),
        Target("connectivitycheck.gstatic.com", "/generate_204", tls = false),
        Target("neverssl.com", "/", tls = false),
    )

    suspend fun probe(socksPort: Int, timeoutMs: Int = 10_000): Long? =
        withContext(Dispatchers.IO) {
            for (target in TARGETS) {
                probeTarget(socksPort, target, timeoutMs)
                    ?.let { return@withContext it }
            }
            null
        }

    private fun readFully(inp: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) throw java.io.EOFException()
            off += r
        }
        return buf
    }

    private fun probeTarget(
        socksPort: Int, target: Target, timeoutMs: Int,
    ): Long? {
        val start = System.currentTimeMillis()
        var socket: Socket? = null
        return try {
            val raw = Socket()
            socket = raw
            raw.tcpNoDelay = true
            raw.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
            raw.soTimeout = timeoutMs
            val out = raw.getOutputStream()
            val inp = raw.getInputStream()
            // Greeting: no-auth only (our local cores).
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greet = readFully(inp, 2)
            if (greet[0].toInt() != 5 || greet[1].toInt() != 0) return null
            val port = if (target.tls) 443 else 80
            val domain = target.host.toByteArray(Charsets.US_ASCII)
            out.write(byteArrayOf(5, 1, 0, 3, domain.size.toByte()) + domain +
                byteArrayOf((port shr 8).toByte(), (port and 0xFF).toByte()))
            out.flush()
            val head = readFully(inp, 4)
            if (head[0].toInt() != 5 || head[1].toInt() != 0) return null
            when (head[3].toInt() and 0xFF) {
                1 -> readFully(inp, 6)
                3 -> { val len = readFully(inp, 1)[0].toInt() and 0xFF
                    readFully(inp, len + 2) }
                4 -> readFully(inp, 18)
                else -> return null
            }
            val conn: Socket = if (target.tls) {
                val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(raw, target.host, port, true) as SSLSocket
                socket = ssl
                ssl.soTimeout = timeoutMs
                ssl.startHandshake()
                ssl
            } else raw
            conn.getOutputStream().apply {
                write(("GET ${target.path} HTTP/1.1\r\nHost: ${target.host}\r\n" +
                    "User-Agent: OnlyWolfVpn\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.US_ASCII)); flush()
            }
            val buf = ByteArray(1024)
            val n = runCatching { conn.getInputStream().read(buf) }.getOrDefault(-1)
            if (n > 0) {
                val text = String(buf, 0, n, Charsets.US_ASCII)
                if (text.startsWith("HTTP/")) return System.currentTimeMillis() - start
            }
            // A completed TLS handshake through the SOCKS proxy is
            // itself real end-to-end traffic. Some exits/targets do
            // not return an HTTP response to this probe; rejecting
            // the tunnel then made a working Aether/output chain
            // look dead and the app kept restarting it.
            if (target.tls) System.currentTimeMillis() - start else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }
}
