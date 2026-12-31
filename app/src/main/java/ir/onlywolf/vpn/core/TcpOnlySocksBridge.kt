package ir.onlywolf.vpn.core

import java.io.EOFException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local SOCKS5 front-end for TCP-only output engines (Psiphon, Tor).
 *
 * Omid's log (build 139): Psiphon WAS connected (DE, SSH, 3 tunnels)
 * but hev sent SOCKS5 UDP ASSOCIATE (cmd 0x03) straight to Psiphon's
 * SOCKS server, which only accepts CONNECT (0x01) and rejected every
 * UDP packet. DNS from the TUN therefore never resolved and the whole
 * internet looked dead even though the tunnel was up.
 *
 * This bridge sits between hev and the engine:
 *  - CONNECT is forwarded through the engine's SOCKS5 (TCP).
 *  - UDP ASSOCIATE is accepted here; DNS (port 53) is converted to
 *    DNS-over-TCP through the engine, so name resolution works with
 *    no leak. Other UDP is dropped quietly (apps fall back to TCP;
 *    QUIC/HTTP3 retries as HTTP/2) instead of erroring the tunnel.
 */
class TcpOnlySocksBridge(
    private val upstreamPort: Int,
    private val engineName: String,
    private val log: (String) -> Unit,
) {
    @Volatile private var running = false
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "tcponly-bridge").apply { isDaemon = true }
    }
    private val udpDropLogged = AtomicBoolean(false)
    private val dnsOkLogged = AtomicBoolean(false)

    fun start(): Boolean {
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("127.0.0.1", PORT))
            server = ss
            running = true
            pool.execute {
                while (running) {
                    val client = try { ss.accept() } catch (_: Exception) { break }
                    pool.execute { handle(client) }
                }
            }
            log("پل TCP/DNS برای $engineName روی 127.0.0.1:$PORT " +
                "← SOCKS موتور 127.0.0.1:$upstreamPort (UDP سایفون/تور ندارد؛ DNS از TCP رد می‌شود)")
            true
        } catch (e: Exception) {
            log("ساخت پل TCP/DNS برای $engineName ناموفق: ${e.message}")
            false
        }
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        pool.shutdownNow()
    }

    /** SOCKS5 CONNECT through the engine; returns connected socket. */
    private fun connectUpstream(host: String, port: Int): Socket {
        val s = Socket()
        s.connect(InetSocketAddress("127.0.0.1", upstreamPort), 15_000)
        s.soTimeout = 20_000
        val out = s.getOutputStream()
        val inp = s.getInputStream()
        out.write(byteArrayOf(5, 1, 0)); out.flush()
        val greet = ByteArray(2); readAll(inp, greet)
        require(greet[0].toInt() == 5 && greet[1].toInt() == 0) {
            "موتور $engineName SOCKS5 را قبول نکرد"
        }
        val addr: ByteArray = if (isIpv4(host)) {
            byteArrayOf(1) + host.split(".").map { it.toInt().toByte() }.toByteArray()
        } else {
            val b = host.toByteArray(Charsets.US_ASCII)
            byteArrayOf(3, b.size.toByte()) + b
        }
        out.write(byteArrayOf(5, 1, 0) + addr +
            byteArrayOf((port shr 8).toByte(), port.toByte()))
        out.flush()
        val head = ByteArray(4); readAll(inp, head)
        require(head[0].toInt() == 5 && head[1].toInt() == 0) {
            "موتور $engineName اتصال به $host:$port را رد کرد (کد ${head[1].toInt() and 0xFF})"
        }
        val atyp = head[3].toInt() and 0xFF
        val skip = when (atyp) {
            1 -> 4
            3 -> inp.read().also { require(it >= 0) }
            4 -> 16
            else -> throw IllegalStateException("پاسخ SOCKS موتور نامعتبر است")
        }
        readAll(inp, ByteArray(skip + 2))
        s.soTimeout = 0
        return s
    }

    private fun handle(client: Socket) {
        var upstream: Socket? = null
        try {
            client.soTimeout = 30_000
            val inp = client.getInputStream()
            val out = client.getOutputStream()
            val greet = ByteArray(2)
            if (inp.read(greet) < 2 || greet[0].toInt() != 5) return
            val nMethods = greet[1].toInt() and 0xFF
            readAll(inp, ByteArray(nMethods))
            out.write(byteArrayOf(5, 0)); out.flush()
            val head = ByteArray(4); readAll(inp, head)
            val cmd = head[1].toInt() and 0xFF
            val atyp = head[3].toInt() and 0xFF
            val host: String = when (atyp) {
                1 -> ByteArray(4).also { readAll(inp, it) }
                    .joinToString(".") { (it.toInt() and 0xFF).toString() }
                3 -> {
                    val len = inp.read(); if (len < 0) return
                    String(ByteArray(len).also { readAll(inp, it) }, Charsets.US_ASCII)
                }
                4 -> InetAddress.getByAddress(
                    ByteArray(16).also { readAll(inp, it) }).hostAddress ?: return
                else -> {
                    out.write(byteArrayOf(5, 8, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                    return
                }
            }
            val portBytes = ByteArray(2); readAll(inp, portBytes)
            val port = ((portBytes[0].toInt() and 0xFF) shl 8) or
                (portBytes[1].toInt() and 0xFF)
            if (cmd == 3) { // UDP ASSOCIATE: handled here, never sent to engine
                handleUdpAssociate(client, inp, out)
                return
            }
            if (cmd != 1) {
                out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                return
            }
            upstream = try {
                connectUpstream(host, port)
            } catch (e: Exception) {
                out.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                return
            }
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1,
                (PORT shr 8).toByte(), PORT.toByte())); out.flush()
            client.soTimeout = 0
            val up = upstream
            val t = Thread {
                runCatching {
                    val buf = ByteArray(16_384)
                    while (true) {
                        val n = up.getInputStream().read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); out.flush()
                    }
                }
                runCatching { client.shutdownOutput() }
            }.apply { isDaemon = true; start() }
            val buf = ByteArray(16_384)
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                up.getOutputStream().write(buf, 0, n)
                up.getOutputStream().flush()
            }
            runCatching { up.shutdownOutput() }
            t.join(5_000)
        } catch (_: Exception) {
            // Client or engine went away.
        } finally {
            runCatching { upstream?.close() }
            runCatching { client.close() }
        }
    }

    private fun handleUdpAssociate(client: Socket, inp: InputStream,
                                   out: java.io.OutputStream) {
        val loc = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        try {
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1,
                (loc.localPort shr 8).toByte(), loc.localPort.toByte()))
            out.flush()
            val receiver = Thread {
                val buf = ByteArray(65_535)
                while (running && !loc.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    try { loc.receive(packet) } catch (_: Exception) { break }
                    val data = buf.copyOfRange(0, packet.length)
                    val from = InetSocketAddress(packet.address, packet.port)
                    pool.execute { handleUdpPacket(loc, from, data) }
                }
            }.apply { isDaemon = true; start() }
            client.soTimeout = 0
            val buf = ByteArray(1024)
            while (inp.read(buf) >= 0) { /* association control */ }
            receiver.interrupt()
        } catch (_: Exception) {
        } finally {
            runCatching { loc.close() }
        }
    }

    private fun handleUdpPacket(loc: DatagramSocket, from: InetSocketAddress,
                                data: ByteArray) {
        // SOCKS5 UDP header: RSV(2) FRAG(1) ATYP DST.ADDR DST.PORT
        if (data.size < 4 || data[2].toInt() != 0) return
        val atyp = data[3].toInt() and 0xFF
        var off = 4
        val host: String = when (atyp) {
            1 -> {
                if (data.size < off + 4) return
                data.copyOfRange(off, off + 4)
                    .joinToString(".") { (it.toInt() and 0xFF).toString() }
                    .also { off += 4 }
            }
            3 -> {
                if (data.size < off + 1) return
                val len = data[off].toInt() and 0xFF; off++
                if (data.size < off + len) return
                String(data.copyOfRange(off, off + len), Charsets.US_ASCII)
                    .also { off += len }
            }
            4 -> {
                if (data.size < off + 16) return
                InetAddress.getByAddress(data.copyOfRange(off, off + 16))
                    .hostAddress?.also { off += 16 } ?: return
            }
            else -> return
        }
        if (data.size < off + 2) return
        val port = ((data[off].toInt() and 0xFF) shl 8) or
            (data[off + 1].toInt() and 0xFF)
        off += 2
        if (port != 53) {
            // TCP-only engine: drop non-DNS UDP silently; apps retry TCP.
            if (udpDropLogged.compareAndSet(false, true)) {
                log("UDP غیر DNS از TUN به $engineName نمی‌رسد (موتور TCP است)؛ " +
                    "برنامه‌ها خودکار به TCP برمی‌گردند، DNS از TCP رد می‌شود")
            }
            return
        }
        val query = data.copyOfRange(off, data.size)
        // DNS-over-TCP through the engine to the resolver the app asked
        // for (mapdns target); fall back to 1.1.1.1 if it is a fake-IP.
        val resolver = if (host.startsWith("100.64.") || host == MAPDNS) "1.1.1.1" else host
        try {
            connectUpstream(resolver, 53).use { tcp ->
                tcp.soTimeout = 10_000
                val o = tcp.getOutputStream()
                o.write(byteArrayOf((query.size shr 8).toByte(), query.size.toByte()))
                o.write(query); o.flush()
                val i = tcp.getInputStream()
                val lenBytes = ByteArray(2); readAll(i, lenBytes)
                val len = ((lenBytes[0].toInt() and 0xFF) shl 8) or
                    (lenBytes[1].toInt() and 0xFF)
                if (len <= 0 || len > 65_535) return
                val resp = ByteArray(len); readAll(i, resp)
                val header = data.copyOfRange(0, off)
                val packet = header + resp
                loc.send(DatagramPacket(packet, packet.size, from))
                if (dnsOkLogged.compareAndSet(false, true)) {
                    log("DNS از داخل $engineName با TCP جواب داد ✓")
                }
            }
        } catch (_: Exception) {
            // Resolver unreachable this time; app retries.
        }
    }

    private fun isIpv4(host: String): Boolean =
        host.split(".").let { p -> p.size == 4 && p.all { it.toIntOrNull() in 0..255 } }

    private fun readAll(inp: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val r = inp.read(buf, off, buf.size - off)
            if (r < 0) throw EOFException()
            off += r
        }
    }

    companion object {
        const val PORT = 10810
        private const val MAPDNS = "198.18.0.2"
    }
}
