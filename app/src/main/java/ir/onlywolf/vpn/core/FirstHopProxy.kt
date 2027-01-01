package ir.onlywolf.vpn.core

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * First-hop proxy (HTTP / HTTPS / SOCKS4 / SOCKS4a / SOCKS5).
 *
 * Why a local bridge: the three engines cannot all speak every proxy
 * type — Tor cannot wrap TLS around an HTTPS proxy, Psiphon upstream
 * does not do SOCKS4, Xray's socks outbound is SOCKS5-only. So the app
 * runs a tiny local SOCKS5 server (127.0.0.1:[BRIDGE_PORT]) that dials
 * the user's proxy itself, and every engine (Xray dialerProxy, Psiphon
 * UpstreamProxyUrl, Tor Socks5Proxy + PT plugin) simply uses that local
 * SOCKS5. One implementation, every combination works the same.
 */
data class ProxySettings(
    val type: String, val host: String, val port: Int,
    val user: String, val pass: String,
    val tls: Boolean = false, val insecure: Boolean = false,
    val sni: String = "", val socksVersion: String = "5",
) {
    val useTls: Boolean get() = type == "https" || tls
    /** Human label without credentials, safe for logs. */
    fun describe(): String = buildString {
        append(
            when {
                type == "socks5" -> "SOCKS$socksVersion"
                useTls -> "HTTPS"
                else -> "HTTP"
            }
        )
        append(" $host:$port")
        if (user.isNotBlank()) append(" (با نام کاربری)")
        if (useTls) append(" TLS SNI=${sni.ifBlank { host }} insecure=$insecure")
    }
}

object FirstHopProxy {
    const val BRIDGE_PORT = 1822
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val HANDSHAKE_TIMEOUT_MS = 15_000

    class ProxyException(message: String) : Exception(message)

    /** Persian/Arabic digits -> ASCII, strip scheme/userinfo/path/port. */
    fun normalizeHost(raw: String): Pair<String, Int?> {
        var h = raw.trim().map { c ->
            when (c) {
                in '۰'..'۹' -> '0' + (c - '۰')
                in '٠'..'٩' -> '0' + (c - '٠')
                else -> c
            }
        }.joinToString("").filter { !it.isWhitespace() }
        h = h.substringAfter("://", h)
        if ('@' in h) h = h.substringAfterLast('@')
        h = h.substringBefore('/').substringBefore('?').substringBefore('#')
        var embeddedPort: Int? = null
        if (h.startsWith("[")) { // [ipv6]:port
            val end = h.indexOf(']')
            if (end > 0) {
                val rest = h.substring(end + 1)
                if (rest.startsWith(":")) embeddedPort = rest.drop(1).toIntOrNull()
                h = h.substring(1, end)
            }
        } else if (h.count { it == ':' } == 1) {
            val p = h.substringAfter(':').toIntOrNull()
            if (p != null) {
                embeddedPort = p
                h = h.substringBefore(':')
            }
        }
        return h.trim('.', ' ') to embeddedPort
    }

    fun normalizePort(raw: String): Int? = raw.trim().map { c ->
        when (c) {
            in '۰'..'۹' -> '0' + (c - '۰')
            in '٠'..'٩' -> '0' + (c - '٠')
            else -> c
        }
    }.joinToString("").filter { it.isDigit() }.toIntOrNull()

    private fun readFully(inp: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) throw EOFException("اتصال وسط پاسخ پروکسی بسته شد ($off/$n بایت)")
            off += r
        }
        return buf
    }

    private fun openSocket(proxy: ProxySettings): Socket {
        val socket: Socket = if (proxy.useTls) {
            val factory: SSLSocketFactory = if (proxy.insecure) {
                val tm = arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
                    override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
                    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
                })
                SSLContext.getInstance("TLS").apply {
                    init(null, tm, SecureRandom())
                }.socketFactory
            } else {
                SSLSocketFactory.getDefault() as SSLSocketFactory
            }
            factory.createSocket()
        } else Socket()
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(proxy.host, proxy.port), CONNECT_TIMEOUT_MS)
        } catch (e: SocketTimeoutException) {
            runCatching { socket.close() }
            throw ProxyException(
                "TCP به پروکسی ${proxy.host}:${proxy.port} در ${CONNECT_TIMEOUT_MS / 1000} ثانیه جواب نداد " +
                    "(آی‌پی/پورت اشتباه است یا پروکسی از ایران مستقیم فیلتر/خاموش است)")
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw ProxyException("اتصال TCP به پروکسی ناموفق: ${e.javaClass.simpleName}: ${e.message}")
        }
        socket.soTimeout = HANDSHAKE_TIMEOUT_MS
        if (socket is SSLSocket) {
            try {
                val sniName = proxy.sni.ifBlank { proxy.host }
                socket.sslParameters = socket.sslParameters.apply {
                    if (!proxy.insecure) endpointIdentificationAlgorithm = "HTTPS"
                    // SNI must be a hostname, not an IP literal.
                    if (sniName.any { it.isLetter() }) {
                        serverNames = listOf(SNIHostName(sniName))
                    }
                }
                socket.startHandshake()
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw ProxyException(
                    "TLS با پروکسی HTTPS ناموفق: ${e.message} " +
                        "(اگر گواهی خودامضاست Insecure را روشن کن؛ SNI را هم چک کن)")
            }
        }
        return socket
    }

    /**
     * Open a TCP stream to [targetHost]:[targetPort] through [proxy].
     * Throws [ProxyException] with a precise Persian reason.
     */
    fun connectVia(proxy: ProxySettings, targetHost: String, targetPort: Int): Socket {
        val socket = openSocket(proxy)
        try {
            val out = socket.getOutputStream()
            val inp = socket.getInputStream()
            when {
                proxy.type == "socks5" && proxy.socksVersion != "5" ->
                    socks4Handshake(proxy, out, inp, targetHost, targetPort)
                proxy.type == "socks5" ->
                    socks5Handshake(proxy, out, inp, targetHost, targetPort)
                else -> httpConnectHandshake(proxy, out, inp, targetHost, targetPort)
            }
            socket.soTimeout = 0
            return socket
        } catch (e: ProxyException) {
            runCatching { socket.close() }
            throw e
        } catch (e: SocketTimeoutException) {
            runCatching { socket.close() }
            throw ProxyException("پروکسی به درخواست اتصال به $targetHost:$targetPort جواب نداد (timeout)")
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw ProxyException("هندشیک پروکسی ناموفق: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun httpConnectHandshake(
        proxy: ProxySettings, out: java.io.OutputStream, inp: InputStream,
        targetHost: String, targetPort: Int,
    ) {
        val authority = if (':' in targetHost) "[$targetHost]:$targetPort"
            else "$targetHost:$targetPort"
        val auth = if (proxy.user.isNotBlank()) {
            "Proxy-Authorization: Basic " + Base64.encodeToString(
                "${proxy.user}:${proxy.pass}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP) + "\r\n"
        } else ""
        out.write(
            ("CONNECT $authority HTTP/1.1\r\nHost: $authority\r\n" +
                "Proxy-Connection: keep-alive\r\nUser-Agent: OnlyWolfVpn\r\n$auth\r\n")
                .toByteArray(Charsets.US_ASCII))
        out.flush()
        // Read headers byte-wise until CRLFCRLF; body bytes after that
        // belong to the tunnel and must not be consumed.
        val head = ByteArrayOutputStream()
        while (head.size() < 16_384) {
            val b = inp.read()
            if (b < 0) break
            head.write(b)
            val t = head.toString(Charsets.US_ASCII.name())
            if (t.endsWith("\r\n\r\n") || t.endsWith("\n\n")) break
        }
        val text = head.toString(Charsets.US_ASCII.name())
        val statusLine = text.lineSequence().firstOrNull()?.trim().orEmpty()
        val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
        when {
            code == 200 -> Unit
            code == 407 -> throw ProxyException(
                "پروکسی HTTP نام کاربری/رمز می‌خواهد یا قبول نکرد (407)؛ یوزر و پس را چک کن")
            code == null -> throw ProxyException(
                "پاسخ پروکسی HTTP معتبر نیست: «${statusLine.take(80)}» " +
                    "(شاید نوع پروکسی HTTP نیست یا TLS لازم دارد/ندارد)")
            else -> throw ProxyException(
                "پروکسی HTTP اتصال به $authority را رد کرد: $statusLine")
        }
    }

    private fun socks5Handshake(
        proxy: ProxySettings, out: java.io.OutputStream, inp: InputStream,
        targetHost: String, targetPort: Int,
    ) {
        val methods = if (proxy.user.isNotBlank()) byteArrayOf(0, 2) else byteArrayOf(0)
        out.write(byteArrayOf(5, methods.size.toByte()) + methods); out.flush()
        val greet = readFully(inp, 2)
        if (greet[0].toInt() != 5) throw ProxyException(
            "پاسخ SOCKS5 معتبر نیست (ورژن ${greet[0].toInt()})؛ شاید نوع پروکسی SOCKS5 نیست")
        when (greet[1].toInt() and 0xFF) {
            0 -> Unit
            2 -> {
                val u = proxy.user.toByteArray(Charsets.UTF_8)
                val p = proxy.pass.toByteArray(Charsets.UTF_8)
                if (u.size > 255 || p.size > 255) throw ProxyException("نام کاربری/رمز SOCKS5 خیلی بلند است")
                out.write(byteArrayOf(1, u.size.toByte()) + u +
                    byteArrayOf(p.size.toByte()) + p); out.flush()
                val auth = readFully(inp, 2)
                if (auth[1].toInt() != 0) throw ProxyException(
                    "نام کاربری/رمز SOCKS5 قبول نشد؛ یوزر و پس را چک کن")
            }
            0xFF -> throw ProxyException(
                "پروکسی SOCKS5 روش احراز هویت ما را قبول نکرد" +
                    if (proxy.user.isBlank()) "؛ احتمالاً نام کاربری/رمز لازم دارد" else "")
            else -> throw ProxyException("روش احراز هویت ناشناخته SOCKS5: ${greet[1].toInt()}")
        }
        val addr: ByteArray = when {
            targetHost.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) ->
                byteArrayOf(1) + targetHost.split('.')
                    .map { it.toInt().toByte() }.toByteArray()
            ':' in targetHost -> {
                val bytes = InetAddress.getByName(targetHost).address
                byteArrayOf(4) + bytes
            }
            else -> {
                val d = targetHost.toByteArray(Charsets.US_ASCII)
                if (d.size > 255) throw ProxyException("نام مقصد خیلی بلند است")
                byteArrayOf(3, d.size.toByte()) + d
            }
        }
        out.write(byteArrayOf(5, 1, 0) + addr +
            byteArrayOf((targetPort shr 8).toByte(), targetPort.toByte())); out.flush()
        val head = readFully(inp, 4)
        if (head[0].toInt() != 5) throw ProxyException("پاسخ CONNECT ساکس۵ معتبر نیست")
        val rep = head[1].toInt() and 0xFF
        // Consume bound address before judging, so errors are precise.
        when (head[3].toInt() and 0xFF) {
            1 -> readFully(inp, 6)
            3 -> { val len = readFully(inp, 1)[0].toInt() and 0xFF; readFully(inp, len + 2) }
            4 -> readFully(inp, 18)
            else -> throw ProxyException("نوع آدرس ناشناخته در پاسخ SOCKS5")
        }
        if (rep != 0) throw ProxyException(
            "پروکسی SOCKS5 اتصال به $targetHost:$targetPort را رد کرد (کد $rep: " +
                when (rep) {
                    1 -> "خطای عمومی"; 2 -> "مجاز نیست"; 3 -> "شبکه در دسترس نیست"
                    4 -> "هاست در دسترس نیست"; 5 -> "اتصال رد شد"
                    6 -> "TTL تمام شد"; 7 -> "دستور پشتیبانی نمی‌شود"
                    8 -> "نوع آدرس پشتیبانی نمی‌شود"; else -> "نامشخص"
                } + ")")
    }

    private fun socks4Handshake(
        proxy: ProxySettings, out: java.io.OutputStream, inp: InputStream,
        targetHost: String, targetPort: Int,
    ) {
        val user = proxy.user.toByteArray(Charsets.UTF_8)
        val isIpv4 = targetHost.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))
        val request: ByteArray = when {
            isIpv4 -> byteArrayOf(4, 1,
                (targetPort shr 8).toByte(), targetPort.toByte()) +
                targetHost.split('.').map { it.toInt().toByte() }.toByteArray() +
                user + byteArrayOf(0)
            proxy.socksVersion == "4a" -> byteArrayOf(4, 1,
                (targetPort shr 8).toByte(), targetPort.toByte(),
                0, 0, 0, 1) + user + byteArrayOf(0) +
                targetHost.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)
            else -> {
                // SOCKS4 has no DNS: resolve locally, send IPv4.
                val ip = runCatching {
                    InetAddress.getAllByName(targetHost)
                        .firstOrNull { it.address.size == 4 }
                }.getOrNull() ?: throw ProxyException(
                    "SOCKS4 فقط آی‌پی قبول می‌کند و $targetHost به IPv4 حل نشد؛ SOCKS4a یا 5 را امتحان کن")
                byteArrayOf(4, 1,
                    (targetPort shr 8).toByte(), targetPort.toByte()) +
                    ip.address + user + byteArrayOf(0)
            }
        }
        out.write(request); out.flush()
        val reply = readFully(inp, 8)
        val code = reply[1].toInt() and 0xFF
        if (code != 90) throw ProxyException(
            "پروکسی SOCKS${proxy.socksVersion} اتصال به $targetHost:$targetPort را رد کرد (کد $code: " +
                when (code) {
                    91 -> "رد شد/ناموفق"; 92 -> "به identd وصل نشد"
                    93 -> "کاربر identd متفاوت است"; else -> "نامشخص"
                } + ")")
    }


    /**
     * SOCKS5 UDP ASSOCIATE through the user's proxy (only SOCKS5 v5
     * can carry UDP; HTTP/SOCKS4 cannot). Returns control socket and
     * the upstream UDP relay address.
     */
    fun udpAssociate(proxy: ProxySettings): Pair<Socket, InetSocketAddress> {
        require(proxy.type == "socks5" && proxy.socksVersion == "5") {
            "فقط پروکسی SOCKS5 می‌تواند UDP رد کند"
        }
        val socket = openSocket(proxy)
        try {
            val out = socket.getOutputStream()
            val inp = socket.getInputStream()
            // Greeting + auth (same as socks5Handshake, then cmd=3).
            val methods = if (proxy.user.isNotBlank()) byteArrayOf(0, 2) else byteArrayOf(0)
            out.write(byteArrayOf(5, methods.size.toByte()) + methods); out.flush()
            val greet = readFully(inp, 2)
            if (greet[0].toInt() != 5) throw ProxyException("پاسخ SOCKS5 معتبر نیست")
            when (greet[1].toInt() and 0xFF) {
                0 -> Unit
                2 -> {
                    val u = proxy.user.toByteArray(Charsets.UTF_8)
                    val pw = proxy.pass.toByteArray(Charsets.UTF_8)
                    out.write(byteArrayOf(1, u.size.toByte()) + u +
                        byteArrayOf(pw.size.toByte()) + pw); out.flush()
                    if (readFully(inp, 2)[1].toInt() != 0)
                        throw ProxyException("نام کاربری/رمز SOCKS5 قبول نشد")
                }
                else -> throw ProxyException("پروکسی SOCKS5 احراز هویت را قبول نکرد")
            }
            out.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
            val head = readFully(inp, 4)
            val rep = head[1].toInt() and 0xFF
            val relay: InetSocketAddress = when (head[3].toInt() and 0xFF) {
                1 -> {
                    val b = readFully(inp, 6)
                    val ip = b.copyOfRange(0, 4)
                        .joinToString(".") { (it.toInt() and 0xFF).toString() }
                    InetSocketAddress(
                        if (ip == "0.0.0.0") proxy.host else ip,
                        ((b[4].toInt() and 0xFF) shl 8) or (b[5].toInt() and 0xFF))
                }
                3 -> {
                    val len = readFully(inp, 1)[0].toInt() and 0xFF
                    val b = readFully(inp, len + 2)
                    InetSocketAddress(
                        String(b.copyOfRange(0, len), Charsets.US_ASCII),
                        ((b[len].toInt() and 0xFF) shl 8) or (b[len + 1].toInt() and 0xFF))
                }
                4 -> {
                    val b = readFully(inp, 18)
                    InetSocketAddress(InetAddress.getByAddress(b.copyOfRange(0, 16)),
                        ((b[16].toInt() and 0xFF) shl 8) or (b[17].toInt() and 0xFF))
                }
                else -> throw ProxyException("نوع آدرس ناشناخته در پاسخ SOCKS5")
            }
            if (rep != 0) throw ProxyException(
                "پروکسی SOCKS5 دستور UDP ASSOCIATE را رد کرد (کد $rep)؛ " +
                    "این پروکسی UDP رد نمی‌کند و وایرگارد/هیستریا۲ از آن کار نمی‌کند")
            socket.soTimeout = 0
            return socket to relay
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }

    /**
     * Real-traffic probe: several targets, first success wins. Returns
     * null on success or the precise failure reasons (one per target).
     */
    fun probe(proxy: ProxySettings, log: (String) -> Unit): String? {
        val targets = listOf(
            "www.cloudflare.com" to 443,
            "www.google.com" to 443,
            "one.one.one.one" to 443,
            "chatgpt.com" to 443,
        )
        val errors = mutableListOf<String>()
        for ((host, port) in targets) {
            val started = System.currentTimeMillis()
            try {
                // A successful CONNECT/handshake to a real target IS
                // the first hop working: that is exactly what every
                // output engine asks it for. Requiring a TLS
                // handshake to the probe target on top rejected
                // working HTTP proxies (first-hop error) when the
                // target/SNI itself was filtered.
                connectVia(proxy, host, port).use {
                    log("تست پروکسی اول موفق: اتصال به $host:$port از داخل ${proxy.describe()} " +
                        "(${System.currentTimeMillis() - started}ms)")
                }
                return null
            } catch (e: Exception) {
                errors += "$host:$port ← ${e.message}"
                log("تست پروکسی اول ناموفق برای $host:$port: ${e.message}")
                // Only proxy-level failures repeat for every target:
                // TCP to the proxy itself, or auth rejection. A target
                // refusing/blocking must not fail a working proxy.
                val m = e.message.orEmpty()
                if (m.contains("TCP به پروکسی") || m.contains("407") ||
                    m.contains("قبول نکرد")) break
            }
        }
        return errors.joinToString("\n")
    }
}

/** Local SOCKS5 server forwarding through the first-hop proxy. */
class ProxyBridge(
    private val proxy: ProxySettings,
    private val log: (String) -> Unit,
) {
    @Volatile private var running = false
    val isRunning: Boolean get() = running && server?.isClosed == false
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "proxy-bridge").apply { isDaemon = true }
    }
    // Psiphon/Tor open many parallel dials; flooding one HTTP proxy
    // with simultaneous CONNECTs makes its servers stall. Bound the
    // number of upstream dials in flight; extra clients queue here.
    private val dialGate = java.util.concurrent.Semaphore(12)
    private val dialLogCount = java.util.concurrent.atomic.AtomicInteger(0)

    fun start(): Boolean {
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("127.0.0.1", FirstHopProxy.BRIDGE_PORT))
            server = ss
            running = true
            pool.execute {
                while (running) {
                    val client = try { ss.accept() } catch (_: Exception) { break }
                    pool.execute { handle(client) }
                }
            }
            log("پل محلی SOCKS5 روی 127.0.0.1:${FirstHopProxy.BRIDGE_PORT} " +
                "← ${proxy.describe()}")
            true
        } catch (e: Exception) {
            log("ساخت پل محلی پروکسی ناموفق: ${e.message}")
            false
        }
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        pool.shutdownNow()
    }

    private fun handle(client: Socket) {
        var upstream: Socket? = null
        try {
            client.soTimeout = 30_000
            val inp = client.getInputStream()
            val out = client.getOutputStream()
            val greet = ByteArray(2)
            readAll(inp, greet)
            if (greet[0].toInt() != 5) return
            val nMethods = greet[1].toInt() and 0xFF
            val methods = ByteArray(nMethods)
            var off = 0
            while (off < nMethods) {
                val r = inp.read(methods, off, nMethods - off)
                if (r < 0) return
                off += r
            }
            out.write(byteArrayOf(5, 0)); out.flush()
            val head = ByteArray(4)
            readAll(inp, head)
            val cmd = head[1].toInt() and 0xFF
            val atyp = head[3].toInt() and 0xFF
            val host: String = when (atyp) {
                1 -> {
                    val b = ByteArray(4); readAll(inp, b)
                    b.joinToString(".") { (it.toInt() and 0xFF).toString() }
                }
                3 -> {
                    val len = inp.read()
                    if (len < 0) return
                    val b = ByteArray(len); readAll(inp, b)
                    String(b, Charsets.US_ASCII)
                }
                4 -> {
                    val b = ByteArray(16); readAll(inp, b)
                    InetAddress.getByAddress(b).hostAddress ?: return
                }
                else -> {
                    out.write(byteArrayOf(5, 8, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                    return
                }
            }
            val portBytes = ByteArray(2); readAll(inp, portBytes)
            val port = ((portBytes[0].toInt() and 0xFF) shl 8) or
                (portBytes[1].toInt() and 0xFF)
            if (cmd == 3) { // UDP ASSOCIATE (Hysteria2 / WireGuard relay)
                handleUdpAssociate(client, inp, out)
                return
            }
            if (cmd != 1) {
                out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                return
            }
            upstream = try {
                dialGate.acquire()
                try {
                    FirstHopProxy.connectVia(proxy, host, port)
                } finally {
                    dialGate.release()
                }
            } catch (e: FirstHopProxy.ProxyException) {
                log("پل پروکسی: اتصال به $host:$port ناموفق: ${e.message}")
                out.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
                return
            }
            if (dialLogCount.incrementAndGet() <= 20)
                log("پل پروکسی: اتصال خروجی به $host:$port از داخل هاپ اول برقرار شد")
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1,
                (FirstHopProxy.BRIDGE_PORT shr 8).toByte(),
                FirstHopProxy.BRIDGE_PORT.toByte())); out.flush()
            client.soTimeout = 0
            val up = upstream ?: return
            runCatching {
                client.tcpNoDelay = true; up.tcpNoDelay = true
                client.receiveBufferSize = 262_144
                client.sendBufferSize = 262_144
                up.receiveBufferSize = 262_144
                up.sendBufferSize = 262_144
            }
            val t = Thread {
                runCatching {
                    val buf = ByteArray(65_536)
                    while (true) {
                        val n = up.getInputStream().read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); out.flush()
                    }
                }
                runCatching { client.shutdownOutput() }
            }.apply { isDaemon = true; start() }
            val buf = ByteArray(65_536)
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                up.getOutputStream().write(buf, 0, n)
                up.getOutputStream().flush()
            }
            runCatching { up.shutdownOutput() }
            t.join(5_000)
        } catch (_: Exception) {
            // Client or upstream went away; nothing actionable.
        } finally {
            runCatching { upstream?.close() }
            runCatching { client.close() }
        }
    }


    private fun handleUdpAssociate(client: Socket, inp: InputStream,
                                   out: java.io.OutputStream) {
        var upstreamControl: Socket? = null
        var localUdp: DatagramSocket? = null
        var upstreamUdp: DatagramSocket? = null
        try {
            val (ctrl, relayAddr) = FirstHopProxy.udpAssociate(proxy)
            upstreamControl = ctrl
            val up = DatagramSocket()
            up.connect(relayAddr)
            upstreamUdp = up
            val loc = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            localUdp = loc
            out.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1,
                (loc.localPort shr 8).toByte(), loc.localPort.toByte()))
            out.flush()
            log("پل پروکسی: UDP ASSOCIATE فعال شد ← ${proxy.describe()}")
            val clientUdpAddr = arrayOfNulls<InetSocketAddress>(1)
            val t1 = Thread {
                val buf = ByteArray(65_535)
                while (true) {
                    val packet = DatagramPacket(buf, buf.size)
                    try { loc.receive(packet) } catch (_: Exception) { break }
                    clientUdpAddr[0] = InetSocketAddress(packet.address, packet.port)
                    val data = buf.copyOfRange(0, packet.length)
                    runCatching { up.send(DatagramPacket(data, data.size)) }
                }
            }.apply { isDaemon = true; start() }
            val t2 = Thread {
                val buf = ByteArray(65_535)
                while (true) {
                    val packet = DatagramPacket(buf, buf.size)
                    try { up.receive(packet) } catch (_: Exception) { break }
                    val dest = clientUdpAddr[0] ?: continue
                    val data = buf.copyOfRange(0, packet.length)
                    runCatching { loc.send(DatagramPacket(data, data.size, dest)) }
                }
            }.apply { isDaemon = true; start() }
            // Association lives as long as the TCP control connection.
            client.soTimeout = 0
            val buf = ByteArray(1024)
            while (inp.read(buf) >= 0) { /* discard */ }
            t1.interrupt(); t2.interrupt()
        } catch (e: Exception) {
            log("پل پروکسی: UDP ASSOCIATE ناموفق: ${e.message}")
            runCatching {
                out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); out.flush()
            }
        } finally {
            runCatching { localUdp?.close() }
            runCatching { upstreamUdp?.close() }
            runCatching { upstreamControl?.close() }
        }
    }

    private fun readAll(inp: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val r = inp.read(buf, off, buf.size - off)
            if (r < 0) throw EOFException()
            off += r
        }
    }
}
