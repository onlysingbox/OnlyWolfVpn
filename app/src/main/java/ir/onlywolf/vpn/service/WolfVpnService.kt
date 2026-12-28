package ir.onlywolf.vpn.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.TrafficStats
import android.net.VpnService
import android.os.Process
import android.os.Build
import android.os.ParcelFileDescriptor
import ir.onlywolf.vpn.MainActivity
import ir.onlywolf.vpn.R
import android.graphics.drawable.Icon
import android.util.Base64
import ir.onlywolf.vpn.core.ConnectionState
import ir.onlywolf.vpn.core.CoreProcess
import ir.onlywolf.vpn.core.LogBus
import ir.onlywolf.vpn.core.LogSource
import ir.onlywolf.vpn.core.SocksProbe
import ir.onlywolf.vpn.core.XrayConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Foreground VpnService enforcing the exact connection order:
 *   1. Aether first, gated on a real traffic test through its SOCKS5.
 *   2. Xray second, dialing the server only through Aether (dialerProxy),
 *      gated on a real traffic test through Xray's SOCKS inbound.
 *   3. TUN last; only then does phone traffic enter the tunnel.
 * Kill switch: if a core dies while connected, the TUN stays established
 * and traffic is blackholed — never a silent direct fallback.
 */
class WolfVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectJob: Job? = null
    private var supervisorJob: Job? = null

    private var aether: CoreProcess? = null
    private var xray: CoreProcess? = null
    private var tunFd: ParcelFileDescriptor? = null
    private var tproxy: TProxyService? = null

    // Notification live stats (duration + traffic) while connected.
    private var notifJob: Job? = null
    private var connectedAtMs: Long = 0L
    private var baseRx: Long = 0L
    private var baseTx: Long = 0L
    private var lastRx: Long = 0L
    private var lastTx: Long = 0L
    private var lastStatsMs: Long = 0L
    private var rxRate: Long = 0L
    private var txRate: Long = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                val outbound = intent.getStringExtra(EXTRA_OUTBOUND_JSON)
                if (outbound.isNullOrBlank()) {
                    setState(ConnectionState.Error("پروفایل", "کانفیگی انتخاب نشده"))
                    stopSelf()
                } else {
                    startForegroundCompat("در حال اتصال…")
                    connect(outbound)
                }
            }
            ACTION_DISCONNECT -> disconnect(userInitiated = true)
        }
        return START_STICKY
    }

    override fun onRevoke() {
        disconnect(userInitiated = true)
        super.onRevoke()
    }

    override fun onDestroy() {
        teardownAll()
        scope.cancel()
        super.onDestroy()
    }

    // ---------------- connection sequence ----------------

    private fun connect(outboundJson: String) {
        if (connectJob?.isActive == true || _state.value.isUp) return
        connectJob = scope.launch {
            try {
                // Stage 1: Aether first, real-traffic gate. Protocol and
                // scan mode come from Settings; with auto-fallback on, a
                // protocol that fails the gate (e.g. MASQUE blocked on
                // Irancell) automatically falls through to the next one.
                setState(ConnectionState.StartingAether)
                val prefs = getSharedPreferences("settings", MODE_PRIVATE)
                val chosen = prefs.getString("aether_protocol", "masque") ?: "masque"
                val scan = prefs.getString("aether_scan", "turbo") ?: "turbo"
                val fallback = prefs.getBoolean("aether_fallback", true)
                val sni = validSni(prefs.getString("aether_sni", "") ?: "")
                val transport = prefs.getString("aether_transport", "h3")?.takeIf { it in listOf("h2","h3","none") } ?: "h3"
                val fragment = prefs.getBoolean("aether_fragment", false)
                val protocols = if (fallback) {
                    listOf(chosen) + listOf("masque", "wg", "gool", "gool-classic").filter { it != chosen }
                } else {
                    listOf(chosen)
                }
                var aetherOk = false
                for ((index, protocol) in protocols.withIndex()) {
                    LogBus.log(
                        LogSource.SYSTEM,
                        "تلاش Aether با پروتکل ${protocolName(protocol)} و اسکن $scan و SNI=$sni و ترنسپورت ${if (transport=="none") "Nothing (پیش‌فرض Aether)" else transport.uppercase()}" + if (transport == "h2" && fragment) " + Fragment" else "" +
                            if (protocols.size > 1) " (${index + 1}/${protocols.size})" else "",
                    )
                    startAether(protocol, scan, sni, transport, fragment)
                    // Gool registers a WireGuard identity through the
                    // MASQUE tunnel; if that registration hangs (seen in
                    // Omid's log: api.devices.cloudflare.com timeout after
                    // MASQUE itself validated), bail out early and fall
                    // back to plain MASQUE instead of waiting/killing a
                    // validated tunnel.
                    // Scan modes need very different time: ironclad /
                    // thorough / stealth legitimately take minutes, so
                    // a flat 90s gate killed WG/Gool scans that were
                    // still working. Scale the gate by scan mode.
                    val scanBase = when (scan) {
                        "balanced" -> 120_000L
                        "thorough" -> 180_000L
                        "stealth" -> 240_000L
                        "ironclad" -> 300_000L
                        else -> AETHER_FALLBACK_TIMEOUT_MS
                    }
                    val timeout = when {
                        protocols.size == 1 -> scanBase + 60_000L
                        protocol == "gool" || protocol == "gool-classic" ->
                            maxOf(scanBase, AETHER_GOOL_TIMEOUT_MS)
                        else -> scanBase
                    }
                    // Registration retries internally (4 tries); only
                    // bail when it is clearly exhausted, otherwise Gool
                    // never gets a chance to finish registering.
                    val goolRegistrationFailed = {
                        (protocol == "gool" || protocol == "gool-classic") &&
                            LogBus.lines.value.takeLast(60).count {
                                it.source == LogSource.AETHER &&
                                    "registration retry" in it.text
                            } >= 3
                    }
                    if (awaitTraffic(
                            XrayConfig.AETHER_SOCKS_PORT, timeout,
                            earlyAbort = goolRegistrationFailed,
                        ) { aether?.isAlive == true }
                    ) {
                        LogBus.log(
                            LogSource.SYSTEM,
                            "Aether با پروتکل ${protocolName(protocol)} وصل شد",
                        )
                        saveBestEndpoint(protocol)
                        aetherOk = true
                        break
                    }
                    LogBus.log(
                        LogSource.SYSTEM,
                        "پروتکل ${protocolName(protocol)} جواب نداد" +
                            if (index < protocols.lastIndex) {
                                "؛ تلاش با پروتکل بعدی…"
                            } else {
                                ""
                            },
                    )
                    aether?.stop()
                    aether = null
                    delay(1_000)
                }
                if (!aetherOk) {
                    fail("Aether", "Aether با هیچ پروتکلی وصل نشد یا تست ترافیک موفق نبود")
                    return@launch
                }
                LogBus.log(LogSource.SYSTEM, "Aether آماده است؛ حالا Xray اجرا می‌شود")

                // Stage 2: Xray via Aether (dialerProxy), real-traffic gate.
                setState(ConnectionState.StartingXray)
                startXray(outboundJson)
                if (!awaitTraffic(XrayConfig.SOCKS_INBOUND_PORT, XRAY_TIMEOUT_MS) {
                        xray?.isAlive == true && aether?.isAlive == true
                    }) {
                    fail("Xray", "Xray از داخل Aether به سرور وصل نشد")
                    return@launch
                }
                LogBus.log(LogSource.SYSTEM, "Xray آماده است؛ حالا TUN فعال می‌شود")

                // Stage 3: TUN last.
                setState(ConnectionState.StartingTun)
                if (!startTun()) {
                    fail("TUN", "ساخت اینترفیس VPN ناموفق بود")
                    return@launch
                }
                connectedAtMs = System.currentTimeMillis()
                _connectedAtMs.value = connectedAtMs
                baseRx = uidRx(); baseTx = uidTx()
                lastRx = baseRx; lastTx = baseTx
                lastStatsMs = connectedAtMs
                rxRate = 0L; txRate = 0L
                setState(ConnectionState.Connected)
                startNotificationUpdater()
                LogBus.log(LogSource.SYSTEM, "متصل شد 🐺 اینترنت بین‌الملل از تونل رد می‌شود")
                startSupervisor()
            } catch (e: CancellationException) {
                // User disconnect cancelled the connect job; disconnect()
                // already tore everything down and set Idle. Don't turn a
                // cancellation into an Error state via fail().
                throw e
            } catch (e: Exception) {
                fail("اتصال", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Poll a real SOCKS5 traffic test until success, death, or deadline. */
    private suspend fun awaitTraffic(
        socksPort: Int,
        timeoutMs: Long,
        earlyAbort: () -> Boolean = { false },
        alive: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!alive()) return false
            if (earlyAbort()) {
                LogBus.log(
                    LogSource.SYSTEM,
                    "ثبت Gool ناموفق بود؛ برگشت به MASQUE ساده…",
                )
                return false
            }
            val ms = SocksProbe.probe(socksPort, timeoutMs = 8_000)
            if (ms != null) {
                LogBus.log(LogSource.SYSTEM, "تست ترافیک واقعی روی پورت $socksPort موفق (${ms}ms)")
                return true
            }
            delay(2_000)
        }
        return false
    }

    private fun validSni(raw: String): String {
        val v = raw.trim().lowercase()
        val ok = v.isNotEmpty() && v.length <= 253 &&
            Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")
                .matches(v)
        return if (ok) v else DEFAULT_SNI
    }

    private fun protocolName(protocol: String): String = when (protocol) {
        "wg" -> "WireGuard"
        "gool" -> "WireGuard over MASQUE (Gool)"
        "gool-classic" -> "WireGuard in WireGuard (Gool Classic)"
        else -> "MASQUE"
    }

    private fun startAether(protocol: String, scan: String, sni: String, transport: String, fragment: Boolean) {
        val dir = File(filesDir, "aether").apply { mkdirs() }
        val bin = File(applicationInfo.nativeLibraryDir, "libaether.so")
        val protocolFlag = when (protocol) {
            "wg" -> "--wg"
            "gool" -> "--gool"
            "gool-classic" -> "--gool-classic"
            else -> "--masque"
        }
        val scanFlag = if (scan in listOf("turbo", "balanced", "thorough", "stealth", "ironclad")) {
            scan
        } else {
            "turbo"
        }
        // Explicit obfuscation profile per protocol family (guide:
        // firewall for MASQUE/Gool, balanced for WG/Classic) so no
        // interactive prompt is left unanswered for any protocol.
        val noize = if (protocol == "masque" || protocol == "gool") "firewall" else "balanced"
        val command = mutableListOf(
            bin.absolutePath,
            protocolFlag, "--scan", scanFlag, "-4",
            "--noize", noize,
            "--bind", "127.0.0.1:${XrayConfig.AETHER_SOCKS_PORT}",
        )
        if (protocol == "wg" || protocol == "gool-classic") {
            command += listOf("--keepalive", "25")
        }
        // TLS fragmentation also fragments WARP API registration calls
        // (any protocol), which is where Gool/WG identity creation
        // was timing out; honor the setting outside MASQUE too.
        if (fragment && protocol != "masque" && protocol != "gool") {
            command += "--fragment"
        }
        // SNI only applies to MASQUE transports (plain MASQUE and Gool's
        // outer MASQUE hop); WireGuard has no TLS ClientHello.
        if (protocol == "masque" || protocol == "gool") {
            command += listOf("--masque-sni", sni)
            if (transport == "h2") {
                command += "--h2"
                if (fragment) command += "--fragment"
            }
        }
        // Manual / found endpoint (Find Best Endpoint in Settings):
        // --peer for MASQUE (and Gool outer hop), --wg-peer for
        // WireGuard (and Gool Classic outer hop). Empty = Aether scans.
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val peerKey = if (protocol == "masque" || protocol == "gool") {
            "aether_peer_masque"
        } else {
            "aether_peer_wg"
        }
        val peer = validPeer(prefs.getString(peerKey, "") ?: "")
        if (peer != null) {
            command += listOf(
                if (protocol == "masque" || protocol == "gool") "--peer" else "--wg-peer",
                peer,
            )
            LogBus.log(LogSource.SYSTEM, "اندپوینت ثابت Aether: $peer")
        }
        if (protocol == "gool-classic" && peer == null) {
            // Both hops scanned automatically; suppresses the
            // interactive peers question.
            command += listOf("--wiw-peers", "auto")
        }
        LogBus.log(
            LogSource.SYSTEM,
            "Aether cmd: ${command.drop(1).joinToString(" ")}",
        )
        // Find Best Endpoint: force a fresh scan once (ignore cached
        // last-good gateway), then clear the flag.
        if (prefs.getBoolean("aether_find_best", false)) {
            command += "--no-quick-reconnect"
            prefs.edit().putBoolean("aether_find_best", false).apply()
            LogBus.log(LogSource.SYSTEM, "Find Best Endpoint: اسکن تازه برای بهترین اندپوینت…")
        } else {
            command += "--quick-reconnect"
        }
        val env = mutableMapOf(
            "HOME" to dir.absolutePath,
            "TMPDIR" to cacheDir.absolutePath,
            // Env equivalents suppress every interactive question and
            // pin identity/config files inside the persisted app data
            // dir, so WG/MASQUE/Gool identities survive restarts and
            // registration happens only once.
            "AETHER_PROTOCOL" to if (protocol == "gool-classic") "gool" else protocol,
            "AETHER_SCAN" to scanFlag,
            "AETHER_IP" to "4",
            "AETHER_NOIZE" to noize,
            "AETHER_CONFIG" to File(dir, "aether.toml").absolutePath,
            "AETHER_WG_CONFIG" to File(dir, "aether-wg.toml").absolutePath,
            "AETHER_MASQUE_CONFIG" to File(dir, "aether-masque.toml").absolutePath,
        )
        if (protocol == "gool-classic") env["AETHER_GOOL_MODE"] = "classic"
        if (protocol == "masque" || protocol == "gool") {
            env["AETHER_MASQUE_SNI"] = sni
            // Nothing: set no transport env at all -> Aether default.
            if (transport == "h2") {
                env["AETHER_MASQUE_HTTP2"] = "1"
                env["AETHER_MASQUE_H2_FRAGMENT"] = if (fragment) "1" else "0"
            } else if (transport == "h3") {
                env["AETHER_MASQUE_HTTP2"] = "0"
            }
        }
        aether = CoreProcess(
            source = LogSource.AETHER,
            command = command,
            workDir = dir,
            env = env,
        ).also { it.start(scope) }
    }

    private fun validPeer(raw: String): String? {
        val v = raw.trim()
        val m = Regex("^(\\d{1,3}(\\.\\d{1,3}){3}):(\\d{1,5})$").matchEntire(v) ?: return null
        val port = m.groupValues[3].toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        if (v.substringBefore(':').split('.').any { (it.toIntOrNull() ?: 999) > 255 }) return null
        return v
    }

    /** Record the endpoint Aether actually connected to (from its logs
     *  or *-lastconn.toml cache) so Settings can show/save it. */
    private fun saveBestEndpoint(protocol: String) {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val peerKey = if (protocol == "masque" || protocol == "gool") {
            "aether_peer_masque"
        } else {
            "aether_peer_wg"
        }
        val manual = validPeer(prefs.getString(peerKey, "") ?: "")
        val fromLogs = LogBus.lines.value.takeLast(120).asReversed().firstNotNullOfOrNull { line ->
            if (line.source != LogSource.AETHER) null
            else Regex("(\\d{1,3}(\\.\\d{1,3}){3}:\\d{1,5})")
                .findAll(line.text).map { it.value }
                .firstOrNull { validPeer(it) != null && !it.startsWith("127.") }
        }
        val fromCache = runCatching {
            File(filesDir, "aether").listFiles()
                ?.filter { it.name.contains("lastconn") }
                ?.firstNotNullOfOrNull { f ->
                    Regex("(\\d{1,3}(\\.\\d{1,3}){3}:\\d{1,5})")
                        .find(f.readText())?.value?.takeIf { validPeer(it) != null }
                }
        }.getOrNull()
        val best = manual ?: fromLogs ?: fromCache ?: return
        prefs.edit()
            .putString("aether_best_endpoint", best)
            .putString("aether_best_protocol", protocol)
            .apply()
        LogBus.log(LogSource.SYSTEM, "بهترین اندپوینت پیدا شد: $best (${protocolName(protocol)})")
    }

    private fun startXray(outboundJson: String) {
        val dir = File(filesDir, "xray").apply { mkdirs() }
        val configFile = File(dir, "config.json")
        configFile.writeText(XrayConfig.build(outboundJson))
        val bin = File(applicationInfo.nativeLibraryDir, "libxray.so")
        xray = CoreProcess(
            source = LogSource.XRAY,
            command = listOf(bin.absolutePath, "run", "-c", configFile.absolutePath),
            workDir = dir,
            env = mapOf(
                "HOME" to dir.absolutePath,
                "TMPDIR" to cacheDir.absolutePath,
                "XRAY_LOCATION_ASSET" to dir.absolutePath,
            ),
        ).also { it.start(scope) }
    }

    private fun startTun(): Boolean {
        val builder = Builder()
            .setSession("OnlyWolfVpn")
            .setMtu(8500)
            .addAddress(TUN_IPV4, 30)
            .addRoute("0.0.0.0", 0)
            // Route IPv6 into the TUN too so it cannot leak around the VPN
            // (tunnel path itself is IPv4; see docs/ARCHITECTURE.md).
            .addAddress(TUN_IPV6, 128)
            .addRoute("::", 0)
            .addDnsServer(MAPDNS_IPV4)
            .setBlocking(false)
        // Split tunnel: if enabled with selected apps, ONLY those apps go
        // through the VPN; everything else uses direct internet normally.
        // Otherwise all apps go through, except our own package (loop
        // prevention for the core processes under the app uid).
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val split = prefs.getBoolean("split_tunnel", false)
        val splitApps = prefs.getStringSet("split_apps", emptySet())
            ?.filter { it != packageName } ?: emptyList()
        if (split && splitApps.isNotEmpty()) {
            var added = 0
            splitApps.forEach { pkg ->
                runCatching { builder.addAllowedApplication(pkg); added++ }
                    .onFailure { LogBus.log(LogSource.TUN, "addAllowedApplication $pkg failed: $it") }
            }
            LogBus.log(LogSource.TUN, "split tunnel: $added app(s) via VPN, rest direct")
            if (added == 0) {
                runCatching { builder.addDisallowedApplication(packageName) }
            }
        } else {
            if (split) LogBus.log(LogSource.TUN, "split tunnel on but no apps selected; all apps via VPN")
            runCatching { builder.addDisallowedApplication(packageName) }
                .onFailure { LogBus.log(LogSource.TUN, "addDisallowedApplication failed: $it") }
        }

        val fd = builder.establish() ?: return false
        tunFd = fd

        val hevConfig = File(filesDir, "hev.yml")
        hevConfig.writeText(
            """
            tunnel:
              name: tun0
              mtu: 8500
              ipv4: $TUN_IPV4
              ipv6: '$TUN_IPV6'
              icmp: 'off'
            socks5:
              port: ${XrayConfig.SOCKS_INBOUND_PORT}
              address: 127.0.0.1
              udp: 'udp'
            mapdns:
              address: $MAPDNS_IPV4
              port: 53
              network: 100.64.0.0
              netmask: 255.192.0.0
              cache-size: 10000
            misc:
              log-level: warn
            """.trimIndent()
        )
        val tp = TProxyService()
        tproxy = tp
        val ok = tp.TProxyStartService(hevConfig.absolutePath, fd.fd)
        LogBus.log(LogSource.TUN, "hev TProxyStartService -> $ok")
        return ok
    }

    // ---------------- kill switch supervisor ----------------

    private fun startSupervisor() {
        supervisorJob?.cancel()
        supervisorJob = scope.launch {
            var probeFailures = 0
            while (isActive && _state.value is ConnectionState.Connected) {
                delay(3_000)
                val aetherAlive = aether?.isAlive == true
                val xrayAlive = xray?.isAlive == true
                if (!aetherAlive || !xrayAlive) {
                    val which = if (!aetherAlive) "Aether" else "Xray"
                    enterKillSwitch("هسته $which قطع شد")
                    break
                }
                // Periodic real-traffic health probe through the tunnel.
                val ms = SocksProbe.probe(XrayConfig.SOCKS_INBOUND_PORT, timeoutMs = 8_000)
                if (ms == null) {
                    probeFailures++
                    LogBus.log(LogSource.SYSTEM, "پروب سلامت تونل ناموفق ($probeFailures/3)")
                    if (probeFailures >= 3) {
                        enterKillSwitch("ترافیک تونل قطع شد")
                        break
                    }
                } else {
                    probeFailures = 0
                }
            }
        }
    }

    private fun enterKillSwitch(reason: String) {
        LogBus.log(LogSource.SYSTEM, "KILL SWITCH: $reason — TUN نگه داشته شد، ترافیک بلاک است")
        // Stop tun2socks so packets entering the TUN are dropped, but keep
        // the TUN interface and routes: no direct-internet fallback.
        runCatching { tproxy?.TProxyStopService() }
        setState(ConnectionState.KillSwitch(reason))
        startForegroundCompat("Kill switch: $reason")
    }

    // ---------------- teardown ----------------

    private fun fail(stage: String, message: String) {
        LogBus.log(LogSource.SYSTEM, "خطا در مرحله $stage: $message")
        teardownAll()
        setState(ConnectionState.Error(stage, message))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun disconnect(userInitiated: Boolean) {
        connectJob?.cancel()
        supervisorJob?.cancel()
        teardownAll()
        setState(ConnectionState.Idle)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Reverse-order teardown: hev -> TUN -> Xray -> Aether. */
    private fun teardownAll() {
        notifJob?.cancel(); notifJob = null
        connectedAtMs = 0L
        _connectedAtMs.value = 0L
        runCatching { tproxy?.TProxyStopService() }
        tproxy = null
        runCatching { tunFd?.close() }
        tunFd = null
        xray?.stop(); xray = null
        aether?.stop(); aether = null
    }

    // ---------------- notification / state ----------------

    private fun setState(state: ConnectionState) {
        _state.value = state
        if (state.isBusy || state.isUp) {
            startForegroundCompat(state.labelFa)
        }
    }

    private fun startForegroundCompat(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "OnlyWolfVPN", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val disconnectIntent = PendingIntent.getService(
            this, 1,
            Intent(this, WolfVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val fa = getSharedPreferences("settings", MODE_PRIVATE)
            .getString("lang", "en") != "en"
        // Full-color logo as the large icon in the notification shade; the
        // status-bar small icon is a monochrome wolf silhouette vector
        // (Android uses only the alpha channel there — a color bitmap
        // renders as a plain white square).
        val logoBitmap = runCatching {
            val b64 = assets.open("logo.webp.b64").bufferedReader().readText()
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
        val connected = _state.value is ConnectionState.Connected
        val durationText = if (connectedAtMs > 0L) {
            formatDuration(System.currentTimeMillis() - connectedAtMs)
        } else {
            ""
        }
        val trafficText = if (connected) {
            val downTotal = (uidRx() - baseRx).coerceAtLeast(0L)
            val upTotal = (uidTx() - baseTx).coerceAtLeast(0L)
            if (fa) {
                "⬇ دانلود ${formatBytes(rxRate)}/s (${formatBytes(downTotal)})" +
                    "  •  ⬆ آپلود ${formatBytes(txRate)}/s (${formatBytes(upTotal)})"
            } else {
                "⬇ Down ${formatBytes(rxRate)}/s (${formatBytes(downTotal)})" +
                    "  •  ⬆ Up ${formatBytes(txRate)}/s (${formatBytes(upTotal)})"
            }
        } else {
            ""
        }
        val timerText = if (durationText.isNotBlank()) (if (fa) "⏱ مدت اتصال: $durationText" else "⏱ Connected: $durationText") else ""
        val bigText = listOf(timerText, text, trafficText).filter { it.isNotBlank() }
            .joinToString("\n")
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("OnlyWolfVPN 🐺")
            .setContentText(listOf(timerText, trafficText).filter { it.isNotBlank() }.joinToString("  •  ").ifBlank { text })
            .setStyle(Notification.BigTextStyle().bigText(bigText))
            .setSmallIcon(R.drawable.ic_stat_wolf)
            .apply { if (logoBitmap != null) setLargeIcon(logoBitmap) }
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat_wolf),
                    if (fa) "قطع اتصال" else "Disconnect",
                    disconnectIntent,
                ).build()
            )
            .apply {
                if (connectedAtMs > 0L) {
                    // Live connection timer counting up in the shade.
                    setWhen(connectedAtMs)
                    setShowWhen(true)
                    setUsesChronometer(true)
                    if (durationText.isNotBlank()) setSubText(durationText)
                } else {
                    setShowWhen(false)
                }
            }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    /** Refresh the notification (timer + traffic) every 2s while connected. */
    private fun startNotificationUpdater() {
        notifJob?.cancel()
        notifJob = scope.launch {
            while (isActive && _state.value is ConnectionState.Connected) {
                delay(1_000)
                val now = System.currentTimeMillis()
                val rx = uidRx(); val tx = uidTx()
                val dt = (now - lastStatsMs).coerceAtLeast(1L)
                rxRate = ((rx - lastRx).coerceAtLeast(0L) * 1000L) / dt
                txRate = ((tx - lastTx).coerceAtLeast(0L) * 1000L) / dt
                lastRx = rx; lastTx = tx; lastStatsMs = now
                // Re-post the foreground notification with fresh stats.
                startForegroundCompat(_state.value.labelFa)
            }
        }
    }

    private fun uidRx(): Long =
        TrafficStats.getUidRxBytes(Process.myUid()).let { if (it < 0) 0L else it }

    private fun uidTx(): Long =
        TrafficStats.getUidTxBytes(Process.myUid()).let { if (it < 0) 0L else it }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1_073_741_824L -> String.format("%.2f GB", bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> String.format("%.1f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> String.format("%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val sec = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec)
        else String.format("%02d:%02d", m, sec)
    }

    companion object {
        const val ACTION_CONNECT = "ir.onlywolf.vpn.CONNECT"
        const val ACTION_DISCONNECT = "ir.onlywolf.vpn.DISCONNECT"
        const val EXTRA_OUTBOUND_JSON = "outbound_json"

        private const val CHANNEL_ID = "onlywolfvpn"
        private const val NOTIF_ID = 1
        private const val TUN_IPV4 = "198.18.0.1"
        private const val TUN_IPV6 = "fc00::1"
        private const val MAPDNS_IPV4 = "198.18.0.2"
        private const val AETHER_TIMEOUT_MS = 180_000L
        private const val AETHER_FALLBACK_TIMEOUT_MS = 90_000L
        private const val AETHER_GOOL_TIMEOUT_MS = 150_000L
        private const val DEFAULT_SNI = "www.cloudflare.com"
        private const val XRAY_TIMEOUT_MS = 90_000L

        private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
        val state: StateFlow<ConnectionState> = _state.asStateFlow()
        private val _connectedAtMs = MutableStateFlow(0L)
        val connectedAtMsFlow: StateFlow<Long> = _connectedAtMs.asStateFlow()

        /** Real in-tunnel ping: timed HTTP request through Xray's SOCKS inbound. */
        suspend fun pingThroughTunnel(): Long? =
            SocksProbe.probe(XrayConfig.SOCKS_INBOUND_PORT, timeoutMs = 10_000)
    }
}
