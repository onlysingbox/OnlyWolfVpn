package ir.onlywolf.vpn.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Real-traffic probe through a local SOCKS5 proxy.
 *
 * Raw SOCKS5 with the destination as a DOMAIN name (ATYP=3): the
 * previous HttpURLConnection probe resolved the probe hostname
 * locally first, so on networks where local DNS is filtered every
 * engine (Xray/Psiphon/Tor/WireGuard) looked dead even when the
 * tunnel itself carried traffic. Here DNS happens inside the
 * tunnel, exactly like the output engines do. Any HTTP answer at
 * all proves bytes crossed; plain HTTP targets avoid TLS/SNI
 * filtering of the probe itself.
 */
object SocksProbe {
    private val TARGETS = listOf(
        "connectivitycheck.gstatic.com" to "/generate_204",
        "cp.cloudflare.com" to "/generate_204",
        "neverssl.com" to "/",
        "www.cloudflare.com" to "/cdn-cgi/trace",
    )

    suspend fun probe(socksPort: Int, timeoutMs: Int = 10_000): Long? =
        withContext(Dispatchers.IO) {
            for ((host, path) in TARGETS) {
                probeTarget(socksPort, host, path, timeoutMs)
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
        socksPort: Int, host: String, path: String, timeoutMs: Int,
    ): Long? {
        val start = System.currentTimeMillis()
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
            socket.soTimeout = timeoutMs
            val out = socket.getOutputStream()
            val inp = socket.getInputStream()
            // Greeting: no-auth only (our local cores).
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greet = readFully(inp, 2)
            if (greet[0].toInt() != 5 || greet[1].toInt() != 0) return null
            val domain = host.toByteArray(Charsets.US_ASCII)
            out.write(byteArrayOf(5, 1, 0, 3, domain.size.toByte()) + domain +
                byteArrayOf(0, 80)); out.flush()
            val head = readFully(inp, 4)
            if (head[0].toInt() != 5 || head[1].toInt() != 0) return null
            when (head[3].toInt() and 0xFF) {
                1 -> readFully(inp, 6)
                3 -> { val len = readFully(inp, 1)[0].toInt() and 0xFF
                    readFully(inp, len + 2) }
                4 -> readFully(inp, 18)
                else -> return null
            }
            out.write(("GET $path HTTP/1.1\r\nHost: $host\r\n" +
                "User-Agent: OnlyWolfVpn\r\nConnection: close\r\n\r\n")
                .toByteArray(Charsets.US_ASCII)); out.flush()
            val buf = ByteArray(1024)
            val n = inp.read(buf)
            if (n <= 0) return null
            val text = String(buf, 0, n, Charsets.US_ASCII)
            if (text.startsWith("HTTP/")) System.currentTimeMillis() - start
            else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }
}
