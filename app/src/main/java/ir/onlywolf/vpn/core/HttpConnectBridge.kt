package ir.onlywolf.vpn.core

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Local HTTP CONNECT proxy that dials through the first-hop SOCKS5.
 *
 * OpenVPN3 (the embedded engine) does NOT support the socks-proxy
 * directive — it is silently ignored and the engine dials the server
 * directly, which is filtered. It does support http-proxy, so the
 * rewritten profile points http-proxy at this bridge and every
 * CONNECT is carried through Aether / the proxy bridge SOCKS5.
 */
class HttpConnectBridge(
    private val socksPort: Int,
    private val log: (String) -> Unit,
) {
    @Volatile private var running = false
    private var server: ServerSocket? = null

    val port: Int get() = server?.localPort ?: -1

    fun start(): Boolean = try {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress("127.0.0.1", 0))
        server = ss
        running = true
        Thread({
            while (running) {
                val client = try { ss.accept() } catch (_: Exception) { break }
                Thread({ handle(client) }, "ovpn-connect").apply {
                    isDaemon = true; start()
                }
            }
        }, "ovpn-http-proxy").apply { isDaemon = true; start() }
        log("پل HTTP CONNECT اوپن‌وی‌پی‌ان: 127.0.0.1:${ss.localPort} ← SOCKS5 هاپ اول پورت $socksPort")
        true
    } catch (e: Exception) {
        log("پل HTTP CONNECT ساخته نشد: ${e.message}")
        false
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
    }

    private fun handle(client: Socket) {
        try {
            client.tcpNoDelay = true
            client.soTimeout = 30_000
            val inp = client.getInputStream()
            val head = readHead(inp) ?: run { client.close(); return }
            val first = head.lineSequence().firstOrNull()?.trim().orEmpty()
            val parts = first.split(Regex("\\s+"))
            require(parts.size >= 2 && parts[0].equals("CONNECT", true)) {
                "درخواست پروکسی نامعتبر: $first"
            }
            val target = parts[1]
            val host = target.substringBeforeLast(':').trim('[', ']')
            val port = target.substringAfterLast(':').toInt()
            log("OpenVPN CONNECT $host:$port از داخل هاپ اول…")
            val upstream = socks5Connect(socksPort, host, port)
            log("OpenVPN به سرور $host:$port از داخل هاپ اول وصل شد ✓")
            val out = client.getOutputStream()
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n"
                .toByteArray(Charsets.US_ASCII))
            out.flush()
            client.soTimeout = 0
            upstream.soTimeout = 0
            val t = Thread({ pump(upstream.getInputStream(), out, client, upstream) },
                "ovpn-down").apply { isDaemon = true; start() }
            pump(inp, upstream.getOutputStream(), client, upstream)
            t.join(2_000)
        } catch (e: Exception) {
            log("OpenVPN CONNECT ناموفق: ${e.message}")
            runCatching {
                client.getOutputStream().write(
                    "HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray(Charsets.US_ASCII))
            }
        } finally {
            runCatching { client.close() }
        }
    }

    private fun pump(inp: InputStream, out: java.io.OutputStream,
                     a: Socket, b: Socket) {
        val buf = ByteArray(32_768)
        try {
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                out.write(buf, 0, n); out.flush()
            }
        } catch (_: Exception) {
        } finally {
            runCatching { a.close() }; runCatching { b.close() }
        }
    }

    private fun readHead(inp: InputStream): String? {
        val sb = StringBuilder()
        var matched = 0
        val end = "\r\n\r\n"
        while (sb.length < 16_384) {
            val c = inp.read()
            if (c < 0) return null
            sb.append(c.toChar())
            matched = if (c.toChar() == end[matched]) matched + 1
                else if (c.toChar() == '\r') 1 else 0
            if (matched == 4) return sb.toString()
        }
        return null
    }

    companion object {
        fun socks5Connect(socksPort: Int, host: String, port: Int): Socket {
            val s = Socket()
            s.tcpNoDelay = true
            s.connect(InetSocketAddress("127.0.0.1", socksPort), 15_000)
            s.soTimeout = 30_000
            val out = s.getOutputStream()
            val inp = s.getInputStream()
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greet = readFully(inp, 2)
            require(greet[0].toInt() == 5 && greet[1].toInt() == 0) {
                "هاپ اول SOCKS5 را قبول نکرد"
            }
            val full = UdpSocksRelay.socksUdpHeader(host, port)
            val addr = full.copyOfRange(3, full.size)
            // addr = ATYP+address+port (UDP header minus RSV+FRAG)
            out.write(byteArrayOf(5, 1, 0) + addr); out.flush()
            val head = readFully(inp, 4)
            val rep = head[1].toInt() and 0xFF
            require(head[0].toInt() == 5 && rep == 0) {
                "هاپ اول اتصال به $host:$port را رد کرد (کد $rep)"
            }
            when (head[3].toInt() and 0xFF) {
                1 -> readFully(inp, 6)
                3 -> { val l = readFully(inp, 1)[0].toInt() and 0xFF
                       readFully(inp, l + 2) }
                4 -> readFully(inp, 18)
                else -> throw IllegalStateException("پاسخ SOCKS5 نامعتبر")
            }
            return s
        }

        private fun readFully(inp: InputStream, n: Int): ByteArray {
            val buf = ByteArray(n); var off = 0
            while (off < n) {
                val r = inp.read(buf, off, n - off)
                require(r >= 0) { "اتصال SOCKS5 وسط پاسخ بسته شد" }
                off += r
            }
            return buf
        }
    }
}
