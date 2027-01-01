package ir.onlywolf.vpn.core

import java.io.EOFException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Local UDP relay through a SOCKS5 first hop (UDP ASSOCIATE).
 *
 * WireGuard inside Xray dials its peer directly and ignores
 * dialerProxy, which would bypass the first hop. The service points
 * the peer endpoint at this relay instead; every datagram is wrapped
 * in a SOCKS5 UDP header and sent through Aether / the proxy bridge,
 * and replies are unwrapped back to the WireGuard socket.
 */
class UdpSocksRelay(
    private val socksPort: Int,
    private val targetHost: String,
    private val targetPort: Int,
    private val log: (String) -> Unit,
) {
    @Volatile private var running = false
    private var local: DatagramSocket? = null
    @Volatile private var upstream: DatagramSocket? = null
    @Volatile private var control: Socket? = null
    @Volatile private var clientAddr: InetSocketAddress? = null
    @Volatile private var lastReassociateMs = 0L

    val port: Int get() = local?.localPort ?: -1
    val isRunning: Boolean get() = running && local?.isClosed == false

    fun start(): Boolean {
        return try {
            val (ctrl, relayAddr) = udpAssociate(socksPort)
            control = ctrl
            // Bind loopback explicitly: Aether's UDP association only
            // serves the control connection's source IP (127.0.0.1);
            // a wildcard socket can source from another interface.
            val up = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            up.receiveBufferSize = 1_048_576
            up.soTimeout = 1_000
            up.connect(relayAddr)
            upstream = up
            val loc = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            loc.receiveBufferSize = 1_048_576
            loc.soTimeout = 1_000
            local = loc
            running = true
            Thread({ pumpLocal(loc) }, "wg-relay-out").apply {
                isDaemon = true; start()
            }
            Thread({ pumpUpstream(loc) }, "wg-relay-in").apply {
                isDaemon = true; start()
            }
            log("رله UDP وایرگارد: 127.0.0.1:${loc.localPort} ← SOCKS5 هاپ اول " +
                "← $targetHost:$targetPort")
            true
        } catch (e: Exception) {
            log("رله UDP وایرگارد ساخته نشد: ${e.message} " +
                "(هاپ اول UDP ASSOCIATE را پشتیبانی نمی‌کند؟)")
            stop()
            false
        }
    }

    fun stop() {
        running = false
        runCatching { local?.close() }
        runCatching { upstream?.close() }
        runCatching { control?.close() }
        local = null; upstream = null; control = null
    }

    @Volatile private var sentCount = 0L
    @Volatile private var recvCount = 0L

    /** Re-run UDP ASSOCIATE when the first hop drops the association
     *  (idle NAT / Aether reconnect). Without this the relay stayed
     *  "up" but silently blackholed WireGuard until full recovery. */
    @Synchronized
    private fun reassociate(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastReassociateMs < 5_000) return upstream != null
        lastReassociateMs = now
        return try {
            val (ctrl, relayAddr) = udpAssociate(socksPort)
            val up = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            up.receiveBufferSize = 1_048_576
            up.soTimeout = 1_000
            up.connect(relayAddr)
            runCatching { upstream?.close() }
            runCatching { control?.close() }
            upstream = up
            control = ctrl
            log("رله UDP وایرگارد دوباره به هاپ اول وصل شد ✓")
            true
        } catch (e: Exception) {
            log("رله UDP وایرگارد: اتصال مجدد به هاپ اول ناموفق: ${e.message}")
            false
        }
    }

    private fun pumpLocal(loc: DatagramSocket) {
        val buf = ByteArray(65_535)
        val header = socksUdpHeader(targetHost, targetPort)
        while (running) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                loc.receive(packet)
            } catch (_: java.net.SocketTimeoutException) { continue }
            catch (_: Exception) { break }
            clientAddr = InetSocketAddress(packet.address, packet.port)
            val wrapped = header + buf.copyOfRange(0, packet.length)
            val up = upstream
            val sent = up != null && runCatching {
                up.send(DatagramPacket(wrapped, wrapped.size))
            }.isSuccess
            if (sent) {
                sentCount++
                if (sentCount == 1L) log("رله UDP: اولین بسته وایرگارد به هاپ اول رفت (${packet.length} بایت)")
                if (sentCount == 20L && recvCount == 0L)
                    log("رله UDP: ۲۰ بسته رفت ولی هنوز پاسخی از سرور وایرگارد نیامده (هندشیک گیر کرده)")
            } else if (reassociate()) {
                runCatching {
                    upstream?.send(DatagramPacket(wrapped, wrapped.size))
                }
            }
        }
    }

    private fun pumpUpstream(loc: DatagramSocket) {
        val buf = ByteArray(65_535)
        while (running) {
            val up = upstream
            if (up == null) { Thread.sleep(500); continue }
            val packet = DatagramPacket(buf, buf.size)
            try {
                up.receive(packet)
            } catch (_: java.net.SocketTimeoutException) {
                // Control connection dead => association is gone.
                if (control?.isClosed == true) reassociate()
                continue
            } catch (_: Exception) {
                if (running && upstream === up) reassociate()
                continue
            }
            val offset = socksUdpHeaderLength(buf, packet.length) ?: continue
            val client = clientAddr ?: continue
            val payload = buf.copyOfRange(offset, packet.length)
            recvCount++
            if (recvCount == 1L) log("رله UDP: اولین پاسخ سرور وایرگارد رسید ✓ هندشیک در جریان است")
            runCatching {
                loc.send(DatagramPacket(payload, payload.size, client))
            }
        }
    }

    companion object {
        /** SOCKS5 UDP ASSOCIATE; returns control socket + relay address. */
        fun udpAssociate(socksPort: Int): Pair<Socket, InetSocketAddress> {
            val ctrl = Socket()
            ctrl.tcpNoDelay = true
            ctrl.connect(InetSocketAddress("127.0.0.1", socksPort), 10_000)
            ctrl.soTimeout = 10_000
            val out = ctrl.getOutputStream()
            val inp = ctrl.getInputStream()
            out.write(byteArrayOf(5, 1, 0)); out.flush()
            val greet = readFully(inp, 2)
            require(greet[0].toInt() == 5 && greet[1].toInt() == 0) {
                "هاپ اول SOCKS5 بدون احراز هویت را قبول نکرد"
            }
            out.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
            val head = readFully(inp, 4)
            require(head[0].toInt() == 5) { "پاسخ UDP ASSOCIATE معتبر نیست" }
            val rep = head[1].toInt() and 0xFF
            require(rep == 0) {
                "هاپ اول UDP ASSOCIATE را رد کرد (کد $rep)؛ " +
                    "وایرگارد/هیستریا۲ از این هاپ رد نمی‌شود"
            }
            val relay: InetSocketAddress = when (head[3].toInt() and 0xFF) {
                1 -> {
                    val b = readFully(inp, 6)
                    val ip = b.copyOfRange(0, 4)
                        .joinToString(".") { (it.toInt() and 0xFF).toString() }
                    val port = ((b[4].toInt() and 0xFF) shl 8) or (b[5].toInt() and 0xFF)
                    InetSocketAddress(
                        if (ip == "0.0.0.0") "127.0.0.1" else ip, port)
                }
                3 -> {
                    val len = readFully(inp, 1)[0].toInt() and 0xFF
                    val b = readFully(inp, len + 2)
                    val host = String(b.copyOfRange(0, len), Charsets.US_ASCII)
                    val port = ((b[len].toInt() and 0xFF) shl 8) or
                        (b[len + 1].toInt() and 0xFF)
                    InetSocketAddress(host, port)
                }
                4 -> {
                    val b = readFully(inp, 18)
                    val port = ((b[16].toInt() and 0xFF) shl 8) or
                        (b[17].toInt() and 0xFF)
                    InetSocketAddress(
                        InetAddress.getByAddress(b.copyOfRange(0, 16)), port)
                }
                else -> throw IllegalStateException("نوع آدرس ناشناخته در پاسخ SOCKS5")
            }
            ctrl.soTimeout = 0
            runCatching { ctrl.keepAlive = true }
            return ctrl to relay
        }

        fun socksUdpHeader(host: String, port: Int): ByteArray {
            val addr: ByteArray = when {
                host.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) ->
                    byteArrayOf(1) + host.split('.')
                        .map { it.toInt().toByte() }.toByteArray()
                ':' in host ->
                    byteArrayOf(4) + InetAddress.getByName(host).address
                else -> {
                    val d = host.toByteArray(Charsets.US_ASCII)
                    byteArrayOf(3, d.size.toByte()) + d
                }
            }
            return byteArrayOf(0, 0, 0) + addr +
                byteArrayOf((port shr 8).toByte(), port.toByte())
        }

        fun socksUdpHeaderLength(buf: ByteArray, length: Int): Int? {
            if (length < 4) return null
            return when (buf[3].toInt() and 0xFF) {
                1 -> 10
                3 -> if (length >= 5) 5 + (buf[4].toInt() and 0xFF) + 2 else null
                4 -> 22
                else -> null
            }?.takeIf { it <= length }
        }

        private fun readFully(inp: InputStream, n: Int): ByteArray {
            val buf = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = inp.read(buf, off, n - off)
                if (r < 0) throw EOFException("اتصال SOCKS5 وسط پاسخ بسته شد")
                off += r
            }
            return buf
        }
    }
}
