package ir.onlywolf.vpn.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.net.VpnService
import android.os.Process
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.net.wifi.WifiManager
import android.telephony.TelephonyManager
import android.content.Context
import ir.onlywolf.vpn.MainActivity
import ir.onlywolf.vpn.R
import android.graphics.drawable.Icon
import android.util.Base64
import ir.onlywolf.vpn.core.ConnectionState
import ir.onlywolf.vpn.core.CoreProcess
import ir.onlywolf.vpn.core.EndpointParser
import ir.onlywolf.vpn.core.FirstHopProxy
import ir.onlywolf.vpn.core.ProxyBridge
import ir.onlywolf.vpn.core.ProxySettings
import ir.onlywolf.vpn.core.LogBus
import ir.onlywolf.vpn.core.LogSource
import ir.onlywolf.vpn.core.SniCatalog
import ir.onlywolf.vpn.core.SocksProbe
import ir.onlywolf.vpn.core.UdpSocksRelay
import ir.onlywolf.vpn.core.WireGuardConfig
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
data class ConnectLane(val name: String, val tag: String, val status: String)

data class EndpointScanState(
    val running: Boolean = false,
    val protocol: String = "",
    val endpoint: String = "",
    val message: String = "",
)

class WolfVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectJob: Job? = null
    private var supervisorJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkRecoverJob: Job? = null
    private val recoveryInProgress =
        java.util.concurrent.atomic.AtomicBoolean(false)
    private var scanJob: Job? = null
    private var scanProcess: CoreProcess? = null

    private var aether: CoreProcess? = null
    @Volatile private var aetherPort: Int = XrayConfig.AETHER_SOCKS_PORT
    private var lastOutboundJson: String? = null
    private var lastProtocol: String = "masque"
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
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var rxRate: Long = 0L
    private var txRate: Long = 0L

    private fun acquireLocks() {
        runCatching {
            if (wakeLock?.isHeld != true) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OnlyWolfVpn::tunnel")
                    .apply { setReferenceCounted(false); acquire() }
            }
            if (wifiLock?.isHeld != true) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "OnlyWolfVpn::wifi")
                    .apply { setReferenceCounted(false); acquire() }
            }
            LogBus.log(LogSource.SYSTEM, "حالت بیدار فعال: صفحه خاموش/قفل هم تونل می‌ماند تا قطع دستی")
        }
    }
    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }; wakeLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }; wifiLock = null
    }

    /**
     * Flight mode / network switch handling (Omid 2027-01-01):
     * toggling airplane mode or switching operator killed the
     * Aether socket while the process stayed "connected" and the
     * chain sat stuck until the slow health probe gave up. On
     * network loss the saved endpoint/path are invalidated; when
     * a network returns, reconnect (or recover) immediately with
     * a fresh scan instead of reusing the dead path. Every step
     * is runCatching-guarded so a callback can never crash the app.
     */
    private fun registerNetworkWatch() {
        if (networkCallback != null) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE)
                as ConnectivityManager
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    runCatching {
                        LogBus.log(LogSource.SYSTEM,
                            "شبکه قطع شد (حالت پرواز/تعویض شبکه)؛ اندپوینت قبلی کنار گذاشته شد")
                        sessionEndpoint = null
                        sessionEndpointProtocol = null
                        failedAetherPaths.clear()
                        currentAetherPath = null
                    }
                }

                override fun onAvailable(network: Network) {
                    runCatching {
                        val prefs = getSharedPreferences(
                            "settings", MODE_PRIVATE)
                        if (!prefs.getBoolean("want_connected", false)) {
                            return@runCatching
                        }
                        networkRecoverJob?.cancel()
                        networkRecoverJob = scope.launch {
                            delay(2_000)
                            runCatching {
                                if (_state.value is ConnectionState.Connected) {
                                    val ms = SocksProbe.probe(
                                        finalSocksPort, timeoutMs = 4_000)
                                    if (ms == null &&
                                        _state.value is ConnectionState.Connected
                                    ) {
                                        LogBus.log(LogSource.SYSTEM,
                                            "شبکه برگشت ولی تونل ترافیک ندارد؛ بازیابی فوری با اسکن تازه…")
                                        recoverTunnel(
                                            "شبکه برگشت (حالت پرواز/تعویض شبکه)")
                                    }
                                } else if (connectJob?.isActive != true &&
                                    !_state.value.isUp
                                ) {
                                    LogBus.log(LogSource.SYSTEM,
                                        "شبکه برگشت؛ اتصال خودکار از سر گرفته می‌شود")
                                    connect(lastOutboundJson
                                        ?: prefs.getString(
                                            "last_outbound", "") ?: "")
                                }
                            }.onFailure {
                                LogBus.log(LogSource.SYSTEM,
                                    "بازیابی شبکه ناموفق بود، برنامه ادامه می‌دهد: ${it.message}")
                            }
                        }
                    }
                }
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }.onFailure {
            LogBus.log(LogSource.SYSTEM,
                "ناظر شبکه فعال نشد، اتصال عادی ادامه دارد: ${it.message}")
        }
    }

    private fun unregisterNetworkWatch() {
        val callback = networkCallback ?: return
        networkCallback = null
        networkRecoverJob?.cancel(); networkRecoverJob = null
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE)
                as ConnectivityManager
            cm.unregisterNetworkCallback(callback)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Sticky restart after system kill / Doze: if user had not
        // disconnected, reconnect automatically.
        if (intent == null) {
            val prefs = getSharedPreferences("settings", MODE_PRIVATE)
            if (prefs.getBoolean("want_connected", false)) {
                acquireLocks()
                registerNetworkWatch()
                startForegroundCompat("در حال اتصال مجدد…")
                connect(prefs.getString("last_outbound", "") ?: "")
            } else stopSelf()
            return START_STICKY
        }
        when (intent.action) {
            ACTION_CONNECT -> {
                sessionEndpoint = null; sessionEndpointProtocol = null
                failedAetherPaths.clear(); currentAetherPath = null
                val outbound = intent.getStringExtra(EXTRA_OUTBOUND_JSON) ?: ""
                getSharedPreferences("settings", MODE_PRIVATE).edit()
                    .putBoolean("want_connected", true)
                    .putString("last_outbound", outbound).apply()
                acquireLocks()
                registerNetworkWatch()
                startForegroundCompat("در حال اتصال…")
                connect(outbound)
            }
            ACTION_DISCONNECT -> disconnect(userInitiated = true)
            ACTION_FIND_BEST -> {
                startForegroundCompat("در حال پیدا کردن بهترین اندپوینت Aether…")
                findBestEndpoint(intent.getStringExtra(EXTRA_PROTOCOL) ?: "masque")
            }
            ACTION_CANCEL_FIND_BEST -> {
                scanJob?.cancel()
                scanProcess?.stop(); scanProcess = null
                _endpointScan.value = EndpointScanState(
                    running = false, message = "اسکن لغو شد",
                )
                if (!_state.value.isUp && !_state.value.isBusy) {
                    stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                }
            }
        }
        return START_STICKY
    }

    override fun onRevoke() {
        disconnect(userInitiated = true)
        super.onRevoke()
    }

    override fun onDestroy() {
        unregisterNetworkWatch()
        releaseLocks()
        teardownAll()
        scope.cancel()
        super.onDestroy()
    }

    // ---------------- connection sequence ----------------


    // Engine chosen on the home screen right oval: xray (default, as
    // before), psiphon, tor, or aether-only. First hop is Aether, unless
    // the user enabled a first-hop HTTP/HTTPS/SOCKS5 proxy in Settings,
    // in which case the proxy connects first and the engine dials
    // through it. TUN is always last.
    private var engine: String = "xray"
    private var finalSocksPort: Int = XrayConfig.SOCKS_INBOUND_PORT
    private var tor: CoreProcess? = null
    private var psiphon: ca.psiphon.PsiphonTunnel? = null
    @Volatile private var psiphonConnected = false
    @Volatile private var psiphonSocksPort = 0
    private var firstHopProxy: ProxySettings? = null
    // Endpoint found for THIS connection session: once found and
    // connected, never search again until manual disconnect +
    // reconnect (recovery reuses it).
    @Volatile private var sessionEndpoint: String? = null
    @Volatile private var sessionEndpointProtocol: String? = null
    @Volatile private var lastUpstreamUrl: String? = null
    // Aether paths (protocol/transport/ip) that connected but whose
    // output engine (Psiphon/Tor/Xray) could not cross. Retrying the
    // SAME path forever is why Aether showed connected on Irancell
    // and MCI while every output failed (Omid 2027-01-01): the next
    // retry must take the NEXT Aether path instead.
    private val failedAetherPaths = mutableSetOf<String>()
    @Volatile private var currentAetherPath: String? = null
    @Volatile private var lastScanPath: String? = null

    private fun markAetherPathFailed() {
        currentAetherPath?.let { path ->
            if (failedAetherPaths.add(path)) {
                LogBus.log(LogSource.SYSTEM,
                    "مسیر اتر $path وصل شد ولی خروجی از آن رد نشد؛ تلاش بعدی مسیر دیگری می‌گیرد")
            }
        }
        sessionEndpoint = null; sessionEndpointProtocol = null
    }
    private var proxyBridge: ProxyBridge? = null
    private var wgRelay: UdpSocksRelay? = null
    @Volatile private var fatalConfigError: String? = null

    private fun readProxySettings(
        prefs: android.content.SharedPreferences,
    ): ProxySettings? {
        if (!prefs.getBoolean("proxy_enabled", false)) return null
        val type = prefs.getString("proxy_type", "socks5") ?: "socks5"
        val (host, embeddedPort) = FirstHopProxy.normalizeHost(
            prefs.getString("proxy_host", "") ?: "")
        val port = FirstHopProxy.normalizePort(
            prefs.getString("proxy_port", "") ?: "") ?: embeddedPort
        if (host.isBlank() || port == null || port !in 1..65535 ||
            type !in listOf("http", "https", "socks5")) {
            LogBus.log(LogSource.PROXY,
                "پروکسی اول فعال است ولی تنظیماتش کامل نیست (نوع=$type هاست=«$host» پورت=$port)؛ " +
                    "در تب ورودی هاست و پورت را چک کن")
            return null
        }
        return ProxySettings(type, host, port,
            (prefs.getString("proxy_user", "") ?: "").trim(),
            prefs.getString("proxy_pass", "") ?: "",
            tls = prefs.getBoolean("proxy_tls", false),
            insecure = prefs.getBoolean("proxy_insecure", false),
            sni = (prefs.getString("proxy_sni", "") ?: "").trim(),
            socksVersion = prefs.getString("proxy_socks_version", "5") ?: "5")
    }

    /** Xray first-hop outbound. HTTP/HTTPS and SOCKS5 go NATIVE
     *  (Xray speaks them itself); routing them through our local
     *  SOCKS5 bridge made outputs fail while the input probe passed.
     *  SOCKS4/4a still uses the bridge. */
    private fun bridgeOutboundJson(): String {
        val proxy = firstHopProxy
        if (proxy != null && proxy.type != "socks5") {
            val server = org.json.JSONObject()
                .put("address", proxy.host).put("port", proxy.port)
            if (proxy.user.isNotBlank()) server.put("users",
                org.json.JSONArray().put(org.json.JSONObject()
                    .put("user", proxy.user).put("pass", proxy.pass)))
            val out = org.json.JSONObject().put("protocol", "http")
                .put("settings", org.json.JSONObject().put("servers",
                    org.json.JSONArray().put(server)))
            if (proxy.useTls) out.put("streamSettings", org.json.JSONObject()
                .put("security", "tls")
                .put("tlsSettings", org.json.JSONObject()
                    .put("serverName", proxy.sni.ifBlank { proxy.host })
                    .put("allowInsecure", proxy.insecure)))
            return out.toString()
        }
        if (proxy != null && proxy.socksVersion == "5" && !proxy.useTls) {
            val server = org.json.JSONObject()
                .put("address", proxy.host).put("port", proxy.port)
            if (proxy.user.isNotBlank()) server.put("users",
                org.json.JSONArray().put(org.json.JSONObject()
                    .put("user", proxy.user).put("pass", proxy.pass)))
            return org.json.JSONObject().put("protocol", "socks")
                .put("settings", org.json.JSONObject().put("servers",
                    org.json.JSONArray().put(server))).toString()
        }
        return org.json.JSONObject()
            .put("protocol", "socks")
            .put("settings", org.json.JSONObject().put(
                "servers", org.json.JSONArray().put(
                    org.json.JSONObject()
                        .put("address", "127.0.0.1")
                        .put("port", FirstHopProxy.BRIDGE_PORT))))
            .toString()
    }

    private fun connect(outboundJson: String) {
        lastOutboundJson = outboundJson
        if (connectJob?.isActive == true || _state.value.isUp) return
        connectJob = scope.launch {
            try {
                // Omid: stay connected until HE disconnects manually.
                // Initial connect retries indefinitely (15s backoff);
                // manual disconnect cancels this job.
                var attempt = 0
                while (!runStages(outboundJson, tunHeld = false, retrying = true)) {
                    fatalConfigError?.let { fatal ->
                        // Impossible combination (e.g. UDP engine via
                        // HTTP proxy): stop with a
                        // clear error instead of fake-connect retrying.
                        fail("پیکربندی", fatal)
                        return@launch
                    }
                    attempt++
                    stopEngines()
                    setState(ConnectionState.Recovering(
                        "اتصال هنوز برقرار نشده؛ تلاش خودکار $attempt…"))
                    LogBus.log(LogSource.SYSTEM,
                        "اتصال اولیه ناموفق (تلاش $attempt)؛ ۱۵ ثانیه بعد دوباره خودکار… تا وقتی خودت قطع کنی ادامه دارد")
                    delay(15_000)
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
                throw e
            } catch (e: Throwable) {
                LogBus.log(LogSource.SYSTEM, "connect failed: ${e.javaClass.name}: ${e.message}")
                fail("اتصال", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /**
     * First hop (proxy or Aether, traffic-tested) -> engine
     * (Xray/Psiphon/Tor/Aether-only, traffic-tested) -> TUN last.
     * With [tunHeld] the TUN/hev stay up (auto-recovery, no leak) and
     * only the cores restart. Returns false after calling fail().
     */
    private suspend fun runStages(outboundJson: String, tunHeld: Boolean, retrying: Boolean = false): Boolean {
        fatalConfigError = null
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (!prefs.getBoolean("aether_auto_default_v1", false)) {
            prefs.edit().putString("aether_protocol", "auto")
                .putBoolean("aether_auto_default_v1", true).apply()
        }
        engine = prefs.getString("engine", "xray")
            ?.takeIf { it in listOf("xray", "psiphon", "tor", "wireguard") } ?: "xray"
        val inputMode = prefs.getString("input_mode", null)
        val proxy = readProxySettings(prefs)
        if ((inputMode == "http" || inputMode == "socks") && proxy == null) {
            if (!tunHeld && !retrying) fail("Proxy",
                "ورودی ${inputMode.uppercase()} انتخاب شده ولی مقادیرش در تب ورودی کامل نیست")
            return false
        }
        firstHopProxy = proxy
        // Impossible combinations: fail clearly, never fake-connect.
        val udpEngine = engine == "wireguard" ||
            (engine == "xray" && outboundJson.contains("\"hysteria\""))
        if (udpEngine && proxy != null &&
            !(proxy.type == "socks5" && proxy.socksVersion == "5")) {
            fatalConfigError =
                "وایرگارد/هیستریا۲ UDP هست و از پروکسی ${proxy.describe()} رد نمی‌شود؛ " +
                "هاپ اول را اتر یا SOCKS5 بگذار"
            LogBus.log(LogSource.SYSTEM, fatalConfigError!!)
            return false
        }
        if (engine == "wireguard" &&
            prefs.getString("wg_outbound", "").isNullOrBlank()) {
            fatalConfigError = "فایل وایرگارد (.conf) در تب خروجی آپلود نشده"
            return false
        }
        LogBus.log(LogSource.SYSTEM,
            "موتور: ${engine.uppercase()}" +
                if (proxy != null) " — هاپ اول: پروکسی ${proxy.type.uppercase()} ${proxy.host}:${proxy.port}"
                else " — هاپ اول: Aether")

        // ---- Stage 1: first hop ----
        var upstreamUrl: String? = null // for Psiphon/Tor
        if (proxy != null) {
            setState(ConnectionState.StartingProxy)
            _lanes.value = listOf(
                ConnectLane(proxy.type.uppercase(), "PROXY", "آزمایش"),
                ConnectLane(engine.replaceFirstChar { it.uppercase() }, "OUT", "آزمایش"),
                ConnectLane("TUN", "VPN", "آزمایش"),
            )
            LogBus.log(LogSource.PROXY,
                "هاپ اول: ${proxy.describe()} — تست ترافیک واقعی…")
            var probeError: String? = null
            var proxyOk = false
            for (attempt in 0 until 3) {
                probeError = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    FirstHopProxy.probe(proxy) {
                        LogBus.log(LogSource.PROXY, it)
                    }
                }
                if (probeError == null) { proxyOk = true; break }
                LogBus.log(LogSource.PROXY, "پروکسی اول جواب نداد (${attempt + 1}/3)")
                if (attempt < 2) delay(2_000)
            }
            if (!proxyOk) {
                if (!tunHeld && !retrying) fail("Proxy",
                    "پروکسی اول وصل نشد: ${probeError?.lineSequence()?.firstOrNull() ?: "chatgpt.com"}")
                return false
            }
            // Chain, in Omid's terms: phone -> input server
            // (HTTP/SOCKS proxy) -> output server -> internet.
            // The output engine dials its OWN server through the
            // input proxy's exit; it never dials direct from the
            // Iranian network, and TUN comes last.
            // Native first hop: Xray/Psiphon/Tor speak HTTP/HTTPS
            // and SOCKS5 themselves, so no local bridge sits in
            // the chain for them. The bridge is only for SOCKS4/4a,
            // TLS-wrapped SOCKS, and the WireGuard UDP relay.
            val needsBridge = engine == "wireguard" ||
                (proxy.useTls && proxy.type == "socks5") ||
                (proxy.type == "socks5" && proxy.socksVersion != "5") ||
                (engine == "tor" && proxy.useTls)
            proxyBridge?.stop(); proxyBridge = null
            if (needsBridge) {
                val bridge = ProxyBridge(proxy) { LogBus.log(LogSource.PROXY, it) }
                if (!bridge.start()) {
                    if (!tunHeld && !retrying) fail("Proxy", "پل محلی پروکسی ساخته نشد")
                    return false
                }
                proxyBridge = bridge
            } else {
                LogBus.log(LogSource.PROXY,
                    "زنجیره: گوشی ← سرور ${proxy.type.uppercase()} ← سرور خروجی ${engine.uppercase()}؛ " +
                        "خروجی مستقیم از اینترنت ایران وصل نمی‌شود و پل اضافه‌ای در مسیر نیست")
            }
            _lanes.value = _lanes.value.mapIndexed { i, l ->
                if (i == 0) l.copy(status = "آماده") else l
            }
            LogBus.log(LogSource.PROXY, "پروکسی اول وصل و تست ترافیک موفق بود")
            upstreamUrl = when {
                proxy.type != "socks5" -> {
                    val auth = if (proxy.user.isNotBlank())
                        java.net.URLEncoder.encode(proxy.user, "UTF-8") + ":" +
                        java.net.URLEncoder.encode(proxy.pass, "UTF-8") + "@" else ""
                    (if (proxy.useTls) "https://" else "http://") +
                        auth + proxy.host + ":" + proxy.port
                }
                proxy.socksVersion == "5" && !proxy.useTls -> {
                    val auth = if (proxy.user.isNotBlank())
                        java.net.URLEncoder.encode(proxy.user, "UTF-8") + ":" +
                        java.net.URLEncoder.encode(proxy.pass, "UTF-8") + "@" else ""
                    "socks5://" + auth + proxy.host + ":" + proxy.port
                }
                else -> "socks5://127.0.0.1:${FirstHopProxy.BRIDGE_PORT}"
            }
        } else {
            setState(ConnectionState.StartingAether)
            if (!startAetherStage(prefs)) {
                if (!tunHeld && !retrying) fail("Aether", "Aether با هیچ پروتکلی وصل نشد یا تست ترافیک موفق نبود")
                return false
            }
            upstreamUrl = "socks5://127.0.0.1:$aetherPort"
        }

        if (proxy == null) LogBus.log(LogSource.SYSTEM,
            "زنجیره: گوشی ← سرور اتر (WARP) ← سرور خروجی ${engine.uppercase()} ← اینترنت؛ " +
                "اتصال به سرور خروجی از خروجیِ سرور اتر انجام می‌شود، نه مستقیم از اینترنت ایران، و TUN آخر است")
        // ---- Stage 2: engine ----
        when (engine) {
            "xray" -> {
                if (outboundJson.isBlank()) {
                    if (!tunHeld && !retrying) fail("پروفایل", "کانفیگی انتخاب نشده")
                    return false
                }
                setState(ConnectionState.StartingXray)
                startXray(outboundJson, if (proxy != null) bridgeOutboundJson() else null)
                finalSocksPort = XrayConfig.SOCKS_INBOUND_PORT
                if (!awaitTraffic(finalSocksPort, XRAY_TIMEOUT_MS) {
                        xray?.isAlive == true &&
                            (proxy != null || aether?.isAlive == true)
                    }) {
                    if (proxy == null) markAetherPathFailed()
                    if (!tunHeld && !retrying) fail("Xray", "Xray از داخل هاپ اول به سرور وصل نشد")
                    return false
                }
            }
            "wireguard" -> {
                setState(ConnectionState.StartingWireGuard)
                val wgOutbound = prefs.getString("wg_outbound", "") ?: ""
                val (wgHost, wgPort) = WireGuardConfig.endpointOf(wgOutbound)
                val firstHopPort = if (proxy != null) FirstHopProxy.BRIDGE_PORT
                    else aetherPort
                wgRelay?.stop()
                val relay = UdpSocksRelay(firstHopPort, wgHost, wgPort) {
                    LogBus.log(LogSource.XRAY, it)
                }
                if (!relay.start()) {
                    if (!tunHeld && !retrying) fail("WireGuard",
                        "رله UDP وایرگارد از هاپ اول رد نشد")
                    return false
                }
                wgRelay = relay
                // Xray wireguard dials directly; endpoint is rewritten
                // to the relay so packets go through the first hop.
                startXray(WireGuardConfig.withRelayEndpoint(wgOutbound, relay.port),
                    if (proxy != null) bridgeOutboundJson() else null)
                finalSocksPort = XrayConfig.SOCKS_INBOUND_PORT
                if (!awaitTraffic(finalSocksPort, XRAY_TIMEOUT_MS) {
                        xray?.isAlive == true &&
                            (proxy != null || aether?.isAlive == true)
                    }) {
                    if (proxy == null) markAetherPathFailed()
                    if (!tunHeld && !retrying) fail("WireGuard",
                        "وایرگارد از داخل هاپ اول به سرور وصل نشد")
                    return false
                }
            }
            "psiphon" -> {
                setState(ConnectionState.StartingPsiphon)
                if (!startPsiphon(upstreamUrl)) {
                    // Next retry must fresh-scan + adopt a new Aether
                    // tunnel on a DIFFERENT path, not reuse this one.
                    if (proxy == null) markAetherPathFailed()
                    else { sessionEndpoint = null; sessionEndpointProtocol = null }
                    if (!tunHeld && !retrying) fail("Psiphon", "سایفون از داخل هاپ اول وصل نشد")
                    return false
                }
                finalSocksPort = psiphonSocksPort
            }
            "tor" -> {
                setState(ConnectionState.StartingTor)
                finalSocksPort = TOR_SOCKS_PORT
                // Selected bridge first; if bootstrap stalls (WARP exit
                // often cannot reach plain guards), automatically retry
                // obfs4 then meek through the same first hop.
                val chosen = prefs.getString("tor_bridge", "none") ?: "none"
                val torRegion = prefs.getString("tor_region", "") ?: ""
                // Bridge fallback, then drop the exit-country pin:
                // a chosen country with no reachable exit stalls the
                // circuit even when guards connect.
                val attempts = if (proxy != null) {
                    // HTTP/HTTPS/SOCKS first hop is TCP-only:
                    // Snowflake needs UDP/STUN and only burns the
                    // whole attempt through it. Plain guards via
                    // the proxy exit first, then obfs4, then meek.
                    (listOf(
                        (if (chosen == "none") "webtunnel" else chosen) to torRegion, "webtunnel" to torRegion,
                        "meek" to "", "obfs4" to torRegion,
                        "none" to torRegion, "none" to "",
                    )).distinct().filter { it.first != "snowflake" }
                } else {
                    (listOf(
                        (if (chosen == "none") "webtunnel" else chosen) to torRegion, "webtunnel" to torRegion,
                        "snowflake" to torRegion, "obfs4" to torRegion,
                        "meek" to "", "none" to "",
                    )).distinct()
                }
                var torOk = false
                for ((i, attempt) in attempts.withIndex()) {
                    val (bridge, region) = attempt
                    LogBus.log(LogSource.TOR,
                        "تلاش تور ${i + 1}/${attempts.size}: پل=$bridge کشور=" +
                            if (region.isBlank()) "خودکار" else region)
                    startTor(proxy, bridge, region)
                    torOk = awaitTraffic(finalSocksPort, TOR_ATTEMPT_MS,
                        probeTimeoutMs = 15_000) {
                        tor?.isAlive == true &&
                            (proxy != null || aether?.isAlive == true)
                    }
                    if (torOk) break
                    LogBus.log(LogSource.TOR,
                        "تلاش تور با پل=$bridge جواب نداد؛ گارد/پل بعدی خودکار…")
                    tor?.stop(); tor = null
                    delay(2_000)
                }
                if (!torOk) {
                    if (proxy == null) markAetherPathFailed()
                    else { sessionEndpoint = null; sessionEndpointProtocol = null }
                    if (!tunHeld && !retrying) fail("Tor", "تور از داخل هاپ اول وصل نشد")
                    return false
                }
            }
            "proxy" -> {
                setState(ConnectionState.StartingProxy)
                startXrayFreedom(bridgeOutboundJson())
                finalSocksPort = XrayConfig.SOCKS_INBOUND_PORT
                if (!awaitTraffic(finalSocksPort, XRAY_TIMEOUT_MS) {
                        xray?.isAlive == true
                    }) {
                    if (!tunHeld && !retrying) fail("Proxy", "ترافیک از پروکسی اول رد نشد")
                    return false
                }
            }
            else -> { // aether-only
                finalSocksPort = aetherPort
            }
        }
        if (_lanes.value.isNotEmpty()) {
            _lanes.value = _lanes.value.map {
                if (it.tag == "OUT" || it.name == engine.replaceFirstChar { c -> c.uppercase() })
                    it.copy(status = "آماده") else it
            }
        }
        lastUpstreamUrl = upstreamUrl
        _finalSocksPort = finalSocksPort
        LogBus.log(LogSource.SYSTEM,
            "موتور ${engine.uppercase()} آماده است (SOCKS محلی $finalSocksPort)؛ حالا TUN فعال می‌شود")

        // ---- Stage 3: TUN last ----
        // Good builds 106-115: TUN/hev went DIRECTLY to the
        // Psiphon/Tor SOCKS port. The TCP/DNS bridge added later
        // (140, re-added 161) made HTTP+Psiphon/Tor show TUN
        // reconnecting: every DNS query opened a fresh engine
        // connection through the HTTP first hop, flooding it until
        // the engine dropped and recovery restarted the tunnel.
        // hev mapdns already handles DNS; keep the direct path.
        val tunPort = finalSocksPort
        if (!tunHeld) {
            setState(ConnectionState.StartingTun)
            if (!startTun(tunPort)) {
                // Do NOT fail()/stopSelf here: the connect loop
                // retries runStages, and a stopped service left the
                // UI stuck on TUN forever. Close the half-open TUN
                // and let the retry rebuild it cleanly.
                LogBus.log(LogSource.TUN,
                    "ساخت TUN ناموفق بود؛ تلاش بعدی خودکار از اول ساخته می‌شود")
                runCatching { tproxy?.TProxyStopService() }; tproxy = null
                runCatching { tunFd?.close() }; tunFd = null
                return false
            }
        }
        return true
    }

    /**
     * Aether first-hop stage.
     *
     * Fixes from Omid's log (build 103): WireGuard DID validate
     * (188.114.99.210:1180, exit 104.28.246.161 IR via EVN, warp=on)
     * and then exited code=143 — our own stop after the stability
     * probe failed. An IR-geolocated WARP exit is still a working
     * tunnel, so a validated Aether log line is now accepted as
     * proof and the stability probe can never kill it alone.
     * Anti-DPI (MASQUE H2) previously waited up to 300s (ironclad)
     * on the first SNI with a pinned H3 endpoint; attempts are now
     * short, fresh-scanned, fragment-forced, and fall back to the
     * proven MASQUE H3 before other protocols.
     */

    private suspend fun startAetherStage(
        prefs: android.content.SharedPreferences,
    ): Boolean {
        val chosen = prefs.getString("aether_protocol", "auto") ?: "auto"
        val scanPref = prefs.getString("aether_scan", "auto") ?: "auto"
        val scan = if (scanPref == "auto") "balanced" else scanPref
        val fallback = prefs.getBoolean("aether_fallback", true)
        val transport = prefs.getString("aether_transport", "auto")
            ?.takeIf { it in listOf("auto", "h2", "h3", "none") } ?: "auto"
        val fragment = prefs.getBoolean("aether_fragment", false)
        // User pick first, then the curated healthy catalog. Legacy
        // installs may hold a whole reordered list; its first entry
        // is the remembered winner and stays first.
        // CluvexStudio Aether rotates its own default SNI list when
        // --masque-sni is omitted; forcing one name (chatgpt.com)
        // broke networks where that name is filtered. Only an
        // explicit user pick is passed.
        // Good builds 106-115 rotated the SNI pool across attempts
        // (user pick / chatgpt.com first). Pinning every attempt to
        // one SNI broke Aether where that name is filtered.
        val sniPool = SniCatalog.pool(prefs.getString("aether_sni", "") ?: "")
        val sni = sniPool.first()
        // Auto endpoint = EXACTLY the manual Best MASQUE/WireGuard
        // button (Omid 2027-01-01: manual finds it and connects,
        // auto did not). The old auto path only deleted the saved
        // peer and hoped Aether's connect scan would find one; it
        // never ran the manual scan. Now Connect first runs the
        // identical scanEndpointOnce() the button runs (same scan
        // stages, transport, SNI and validation), which saves the
        // winner into the field; the first matching attempt below
        // then connects to that exact endpoint.
        // WireGuard same as MASQUE (Omid 2027-01-01): auto finds
        // the endpoint for the chosen protocol family and places
        // it visibly in its field (MASQUE or WireGuard).
        val autoScanProtocol =
            if (chosen == "wg" || chosen == "gool-classic") "wg" else "masque"
        var autoPeer: String? = null
        if (prefs.getBoolean("aether_endpoint_auto", true)) {
            // Only the protocol this connection needs is scanned.
            // Scanning the other field too burned up to another
            // minute before connecting (Omid 2027-01-01: once an
            // endpoint is found and connected, stop searching).
            // The manual buttons still scan either field on demand.
            // Auto endpoint MUST actually search on Connect
            // (Omid 2027-01-01: auto does not work). The saved-peer
            // shortcut never scanned: it reused a stale endpoint
            // from a previous network and announced it as found.
            // Only an endpoint already found AND connected in this
            // session is reused (no repeated search until manual
            // disconnect + reconnect, as he asked).
            if (sessionEndpoint != null &&
                sessionEndpointProtocol == autoScanProtocol) {
                autoPeer = sessionEndpoint
                LogBus.log(LogSource.SYSTEM,
                    "اندپوینت این اتصال قبلاً پیدا شده: $autoPeer؛ جستجوی تکراری انجام نمی‌شود تا قطع و وصل دستی")
            } else {
                LogBus.log(LogSource.SYSTEM,
                    "اندپوینت خودکار: مثل دکمه دستی بهترین ${protocolName(autoScanProtocol)} اسکن می‌شود…")
                // The scan process IS a connected Aether tunnel.
                // Killing it and reconnecting pinned to the found
                // endpoint (often with a different transport than
                // the stage that found it) is why the endpoint was
                // found but Psiphon/Tor then never connected.
                // Good builds kept ONE Aether process: adopt the
                // scan tunnel itself as the first hop.
                val adoptScan = chosen == "auto" ||
                    chosen == autoScanProtocol
                val ok = scanEndpointOnce(autoScanProtocol, quick = true,
                    keepAliveOnSuccess = adoptScan)
                autoPeer = if (ok) validPeer(prefs.getString(
                    if (autoScanProtocol == "wg") "aether_peer_wg"
                    else "aether_peer_masque", "") ?: "") else null
                if (autoPeer != null) {
                    sessionEndpoint = autoPeer
                    sessionEndpointProtocol = autoScanProtocol
                }
                if (ok && adoptScan && scanProcess?.isAlive == true) {
                    val probeMs = SocksProbe.probe(
                        SCAN_SOCKS_PORT, timeoutMs = 8_000)
                    // Adopt ONLY with real traffic. Accepting a
                    // merely-validated scan tunnel (if(true) before)
                    // showed Aether connected on Irancell AND MCI
                    // while every output (Tor/Psiphon/Xray/WireGuard)
                    // failed through it. The probe now resolves DNS
                    // inside the tunnel, so a failure here is a
                    // tunnel that does not carry data: kill it and
                    // let the normal attempts try other
                    // protocols/transports fresh.
                    if (probeMs != null) {
                        currentAetherPath = lastScanPath
                        aether = scanProcess; scanProcess = null
                        aetherPort = SCAN_SOCKS_PORT
                        lastProtocol = prefs.getString(
                            "aether_last_protocol", autoScanProtocol)
                            ?: autoScanProtocol
                        LogBus.log(LogSource.SYSTEM,
                            "✅ اندپوینت پیدا شد و همان تونل اسکن هاپ اول ماند: " +
                                "$autoPeer (SOCKS $SCAN_SOCKS_PORT" +
                                (probeMs?.let { ", ترافیک واقعی ${it}ms" } ?: "") +
                                ")؛ خروجی از داخل همین اتر وصل می‌شود")
                        _endpointScan.value = EndpointScanState(
                            running = false, protocol = autoScanProtocol,
                            endpoint = autoPeer ?: "",
                            message = "✅ اندپوینت پیدا شد و در فیلدش گذاشته شد: $autoPeer",
                        )
                        return true
                    }
                    LogBus.log(LogSource.SYSTEM,
                        "تونل اسکن ترافیک واقعی نداشت؛ قبول نیست، تلاش‌های عادی با مسیرهای دیگر ادامه پیدا می‌کند")
                    scanProcess?.stop(); scanProcess = null
                    autoPeer = null
                    sessionEndpoint = null; sessionEndpointProtocol = null
                }
            }
            LogBus.log(LogSource.SYSTEM,
                if (autoPeer != null)
                    "✅ اندپوینت ${protocolName(autoScanProtocol)} پیدا شد و در فیلدش گذاشته شد: $autoPeer؛ جستجو متوقف شد و اتصال شروع می‌شود"
                else
                    "اندپوینت ${protocolName(autoScanProtocol)} پیدا نشد")
            LogBus.log(LogSource.SYSTEM,
                if (autoPeer != null)
                    "✅ اندپوینت خودکار پیدا و در فیلد گذاشته شد: $autoPeer"
                else
                    "اندپوینت خودکار پیدا نشد؛ اتصال با اسکن تازه ادامه پیدا می‌کند")
            // Announce in Settings/Input endpoint card too, with
            // the endpoint visible in its MASQUE/WireGuard field.
            _endpointScan.value = EndpointScanState(
                running = false, protocol = autoScanProtocol,
                endpoint = autoPeer ?: "",
                message = if (autoPeer != null)
                    "✅ اندپوینت ${protocolName(autoScanProtocol)} پیدا شد و در فیلدش گذاشته شد: $autoPeer"
                else
                    "اندپوینت ${protocolName(autoScanProtocol)} پیدا نشد؛ اتصال با اسکن تازه ادامه دارد",
            )
        }
        LogBus.log(LogSource.SYSTEM,
            "SNI: $sni")
        aetherPort = XrayConfig.AETHER_SOCKS_PORT

        data class Attempt(
            val protocol: String, val sni: String, val transport: String,
            val scan: String, val timeoutMs: Long,
            val freshPeer: Boolean = false,
            val noize: String? = null, val peer: String? = null,
            val forceFragment: Boolean = false,
            val nat64: String? = null,
            val ipVersion: Int = 4,
        )
        fun masqueAttempts(tr: String, count: Int, timeout: Long,
            scanMode: String = "balanced") =
            sniPool.take(count).map {
                Attempt("masque", it, tr, scanMode, timeout,
                    freshPeer = true, forceFragment = tr == "h2")
            }
        // CluvexStudio Aether way (Omid 2027-01-01): ONE Aether
        // process, no parallel race, no separate pre-scan, no
        // pinned endpoint. Aether itself scans, validates real
        // traffic, picks the best endpoint for this network and
        // reconnects on its own. Endpoint is fully automatic.
        val operator = detectOperator()
        LogBus.log(LogSource.SYSTEM,
            "اپراتور شناسایی‌شده: " + when (operator) {
                "irancell" -> "ایرانسل؛ همه مسیرها بررسی می‌شوند، اول MASQUE با H2"
                "mci" -> "همراه اول؛ ترتیب قبلی"
                else -> "نامشخص/وای‌فای؛ ترتیب قبلی"
            })
        val attempts: List<Attempt> = buildList {
            when {
                chosen == "auto" && engine == "psiphon" -> {
                    // Irancell auto must check ALL paths correctly,
                    // not only WireGuard-over-MASQUE (Omid
                    // 2027-01-01): Psiphon crosses plain MASQUE
                    // (proven build 111), so MASQUE H2/H3 go first
                    // and Gool is still checked after, below.

                    // Regression 107/108: Auto could land on
                    // Gool+NAT64-auto, which Psiphon cannot cross,
                    // while MASQUE H3 carried Psiphon DE fine
                    // before. For Psiphon output stay on proven
                    // MASQUE H3 (more SNIs, longer), NAT64 off.
                    // Irancell + Psiphon (Omid log 2027-01-01):
                    // H3 hunting stalls there while H2/TCP is the
                    // path that answers, so H2 goes first THERE.
                    // On MCI plain MASQUE H3 is the proven Psiphon
                    // path (good builds 111-115); H2-first on every
                    // operator made Aether connect while Psiphon
                    // never crossed (Omid 2027-01-01).
                    if (operator == "irancell") {
                        add(Attempt("masque", sni, "h2", "balanced", 60_000,
                            freshPeer = true, forceFragment = true, ipVersion = 6))
                        addAll(masqueAttempts("h2", 2, 60_000))
                    } else {
                        addAll(masqueAttempts("h3", 4, 60_000, "balanced"))
                        addAll(masqueAttempts("h2", 2, 60_000))
                    }
                    // Irancell settings: only WireGuard over
                    // MASQUE (Gool) worked (Omid 2027-01-01).
                    add(Attempt("gool", sni, "h2", "balanced", 90_000,
                        freshPeer = true, forceFragment = true,
                        nat64 = "off", ipVersion = 6))
                    add(Attempt("gool", sni, "h2", "balanced", 90_000,
                        freshPeer = true, forceFragment = true,
                        nat64 = "off"))
                    addAll(masqueAttempts("h3", 6, 60_000, "balanced"))
                    add(Attempt("gool", sni, "h3", "balanced", 120_000, freshPeer = true, nat64 = "off"))
                    add(Attempt("wg", sni, "none", "balanced", 75_000,
                        freshPeer = true, noize = "aggressive"))
                }
                chosen == "auto" -> {
                    if (operator == "irancell") {
                        // Plain MASQUE first (IPv6+H2 is the path
                        // that answered on Irancell), Gool after:
                        // outputs (Xray/Tor/WireGuard) cross plain
                        // MASQUE, but through Gool's double tunnel
                        // Aether showed connected while no output
                        // ever crossed (Omid 2027-01-01).
                        add(Attempt("masque", sni, "h2", "balanced", 60_000,
                            freshPeer = true, forceFragment = true, ipVersion = 6))
                        addAll(masqueAttempts("h2", 2, 60_000))
                        add(Attempt("gool", sni, "h2", "balanced", 90_000,
                            freshPeer = true, forceFragment = true,
                            nat64 = "off", ipVersion = 6))
                        add(Attempt("gool", sni, "h2", "balanced", 90_000,
                            freshPeer = true, forceFragment = true,
                            nat64 = "off"))
                    }
                    // Same presets that connect manually, in order:
                    // Fast (H3 turbo) -> Anti-DPI (H2+fragment) ->
                    // Gool -> WireGuard -> Classic.
                    addAll(masqueAttempts("h3", 6, 60_000, "balanced"))
                    addAll(masqueAttempts("h2", 2, 60_000))
                    add(Attempt("gool", sni, "h3", "balanced", 120_000, freshPeer = true))
                    add(Attempt("gool", sni, "h3", "balanced", 120_000, freshPeer = true, nat64 = "off"))
                    add(Attempt("wg", sni, "none", "balanced", 75_000,
                        freshPeer = true, noize = "aggressive"))
                    add(Attempt("gool-classic", sni, "none", "balanced",
                        120_000, freshPeer = true, noize = "aggressive"))
                }
                chosen == "masque" && transport == "h2" -> {
                    // Anti-DPI log (build 103): H2 TCP to a forced
                    // peer 162.159.198.2:443 with fragmented
                    // ClientHello never validated. So: proven H3
                    // first with SNI rotation, then H2 across
                    // several SNIs AND seed endpoints with a longer
                    // 60s window each (fresh scan, no pinned peer).
                    addAll(masqueAttempts("h3", 4, 60_000))
                    addAll(masqueAttempts("h2", 4, 60_000))
                    if (fallback) {
                        add(Attempt("gool", sni, "h3", "balanced", 120_000, freshPeer = true))
                        add(Attempt("wg", sni, "none", "balanced", 75_000,
                            freshPeer = true, noize = "aggressive"))
                    }
                }
                chosen == "masque" -> {
                    if (transport == "auto") {
                        // Auto transport: H3 first, H2+fragment next.
                        addAll(masqueAttempts("h3", 4, 60_000))
                        addAll(masqueAttempts("h2", 4, 60_000))
                    } else {
                        addAll(masqueAttempts(
                            if (transport == "none") "h3" else transport, 1, 90_000))
                    }
                    // Fast mode (MASQUE H3 + turbo) must stay MASQUE:
                    // falling back to Gool silently applied the
                    // user's NAT64 setting and showed Connected with
                    // no traffic. Other MASQUE modes may fall back,
                    // Gool first with NAT64 off if NAT64 breaks it.
                    val fastMode = transport == "h3" && scanPref == "turbo"
                    if (fallback && !fastMode) {
                        add(Attempt("gool", sni, "h3", "balanced", 120_000, freshPeer = true))
                        add(Attempt("gool", sni, "h3", "balanced", 120_000,
                            freshPeer = true, nat64 = "off"))
                        add(Attempt("wg", sni, "none", "balanced", 75_000,
                            freshPeer = true, noize = "aggressive"))
                    }
                }
                chosen == "wg" -> {
                    // Fresh scans + aggressive noize + DNS/NTP ports
                    // Aether's own scan does not try. No pinned dead
                    // endpoint, no 180s waits.
                    // First attempt uses the endpoint just found
                    // on Connect; later attempts fresh-scan.
                    add(Attempt("wg", sni, "none", "balanced", 75_000,
                        freshPeer = true, noize = "aggressive"))
                    add(Attempt("wg", sni, "none", "balanced", 75_000,
                        freshPeer = true, noize = "aggressive", ipVersion = 6))
                    add(Attempt("wg", sni, "none", "thorough", 90_000,
                        freshPeer = true, noize = "aggressive"))
                    if (fallback) {
                        addAll(masqueAttempts("h3", 1, 90_000))
                        add(Attempt("gool", sni, "h3", "balanced", 120_000, freshPeer = true))
                    }
                }
                else -> {
                    add(Attempt(chosen, sni, transport, scan, 150_000,
                        freshPeer = true,
                        noize = if (chosen == "gool-classic") "aggressive" else null))
                    add(Attempt(chosen, sni, transport, "thorough", 150_000,
                        freshPeer = true,
                        noize = if (chosen == "gool-classic") "aggressive" else null))
                    if (fallback) addAll(masqueAttempts("h3", 1, 90_000))
                }
            }
        }
        val liveAttempts = attempts.filter {
            "${it.protocol}/${it.transport}/${it.ipVersion}" !in failedAetherPaths
        }.ifEmpty {
            // Every path already failed once: start over rather
            // than never trying again.
            failedAetherPaths.clear(); attempts
        }
        for ((index, attempt) in liveAttempts.withIndex()) {
            val protocol = attempt.protocol
            LogBus.log(LogSource.SYSTEM,
                "تلاش Aether ${index + 1}/${liveAttempts.size}: " +
                    "${protocolName(protocol)} اسکن=${attempt.scan} " +
                    "SNI=${attempt.sni} ترنسپورت=${attempt.transport.uppercase()}" +
                    if (fragment && attempt.transport == "h2") " + Fragment" else "")
            if (protocol != "masque" && !identityExists(protocol)) {
                registerIdentities(protocol)
            }
            val logBaseline = LogBus.lines.value
            // First matching attempt uses the endpoint the auto
            // scan just found (exactly what manual Best + Connect
            // did); later attempts fresh-scan as before.
            val peerForAttempt = autoPeer?.takeIf {
                (autoScanProtocol == "masque" &&
                    (protocol == "masque" || protocol == "gool")) ||
                    (autoScanProtocol == "wg" &&
                        (protocol == "wg" || protocol == "gool-classic"))
            }
            if (peerForAttempt != null) autoPeer = null
            aether = startAether(
                protocol, attempt.scan, attempt.sni, attempt.transport,
                fragment || attempt.forceFragment ||
                    protocol == "wg" || protocol == "gool-classic",
                useFixedPeer = peerForAttempt == null && !attempt.freshPeer,
                quickReconnect = if (attempt.freshPeer) false else null,
                noizeOverride = attempt.noize,
                peerOverride = peerForAttempt,
                nat64Override = attempt.nat64,
                ipVersion = attempt.ipVersion,
            )
            // Aether's own validated line (incl. an IR WARP exit) is
            // proof the tunnel carries data.
            val validated = {
                scanLines(logBaseline).any {
                    it.source == LogSource.AETHER &&
                        ("tunnel validated" in it.text ||
                            "warp=on" in it.text || "warp on" in it.text)
                }
            }
            val earlyAbort = {
                val lines = scanLines(logBaseline)
                    .filter { it.source == LogSource.AETHER }
                ((protocol == "gool" || protocol == "gool-classic") &&
                    lines.count { "registration retry" in it.text } >= 3) ||
                    (protocol == "wg" &&
                        lines.count { "tunnel considered dead" in it.text } >= 2)
            }
            val trafficOk = awaitTraffic(
                XrayConfig.AETHER_SOCKS_PORT,
                // Saved/found peer: connect is fast or it is dead on
                // this network; cap it so a stale peer cannot burn
                // the full attempt window before fresh scanning.
                if (peerForAttempt != null)
                    minOf(attempt.timeoutMs, 30_000L)
                else attempt.timeoutMs,
                earlyAbort = earlyAbort,
            ) { aether?.isAlive == true }
            if (trafficOk) {
                // Real traffic is mandatory: a validated log line
                // (e.g. Gool's outer MASQUE warp=on while the inner
                // NAT64 hop is dead) must NOT show Connected with
                // no internet. SocksProbe accepts any HTTP answer
                // incl. plain HTTP, so an IR WARP exit still passes.
                // Stability: retry the probe, but NEVER kill a
                // validated, still-alive tunnel on probe failure.
                var stableMs: Long? = null
                repeat(3) {
                    if (stableMs == null && aether?.isAlive == true) {
                        stableMs = SocksProbe.probe(
                            XrayConfig.AETHER_SOCKS_PORT, timeoutMs = 8_000)
                        if (stableMs == null) delay(2_000)
                    }
                }
                if (aether?.isAlive == true && stableMs != null) {
                    LogBus.log(LogSource.SYSTEM,
                        "Aether با پروتکل ${protocolName(protocol)} وصل شد" +
                            " و پایدار است (${stableMs}ms)")
                    saveBestEndpoint(protocol)
                    sessionEndpoint = validPeer(prefs.getString(
                        if (protocol == "wg" || protocol == "gool-classic")
                            "aether_peer_wg" else "aether_peer_masque", "") ?: "")
                        ?: sessionEndpoint
                    sessionEndpointProtocol =
                        if (protocol == "wg" || protocol == "gool-classic") "wg" else "masque"
                    if (protocol == "masque") {
                        // Remember the winner WITHOUT overwriting the
                        // user's own SNI pick in the UI.
                        prefs.edit()
                            .putString("aether_best_sni", attempt.sni).apply()
                        LogBus.log(LogSource.SYSTEM,
                            "بهترین SNI این شبکه: ${attempt.sni}")
                    }
                    lastProtocol = protocol
                    currentAetherPath =
                        "$protocol/${attempt.transport}/${attempt.ipVersion}"
                    prefs.edit().putString("aether_last_protocol", protocol)
                        .putString("aether_last_transport", attempt.transport).apply()
                    LogBus.log(LogSource.SYSTEM,
                        "✅ وصل شد؛ جستجوی اندپوینت متوقف شد")
                    return true
                }
                LogBus.log(LogSource.SYSTEM,
                    "تونل ${protocolName(protocol)} واقعاً قطع شد؛ تلاش بعدی")
            } else if (engine == "psiphon" && protocol == "masque" &&
                validated() && aether?.isAlive == true) {
                // Pre-108 behaviour that carried Psiphon DE: a
                // validated MASQUE tunnel is accepted even if the
                // HTTP probe destinations are blocked; Psiphon
                // itself is traffic-tested next.
                LogBus.log(LogSource.SYSTEM,
                    "Aether MASQUE validated شد؛ برای سایفون قبول است و تست ترافیک روی خود سایفون انجام می‌شود")
                lastProtocol = protocol
                currentAetherPath =
                    "$protocol/${attempt.transport}/${attempt.ipVersion}"
                return true
            } else {
                if (validated()) LogBus.log(LogSource.SYSTEM,
                    "Aether در لاگ validated شد ولی تست ترافیک واقعی رد شد؛ " +
                        "این اتصال قبول نیست (اینترنت ندارد) و تلاش بعدی انجام می‌شود")
                LogBus.log(LogSource.SYSTEM,
                    "پروتکل ${protocolName(protocol)} جواب نداد" +
                        if (index < liveAttempts.lastIndex) "؛ تلاش بعدی…" else "")
            }
            aether?.stop(); aether = null
            delay(1_000)
        }
        // Every attempt failed: the pinned session endpoint is dead
        // on this network. Clear it so recovery/retry fresh-scans
        // instead of reusing it forever (stuck TUN/reconnecting).
        sessionEndpoint = null; sessionEndpointProtocol = null
        return false
    }

    // ---- Psiphon engine (instead of Xray) ----

    /** Psiphon: the chosen country itself must connect (Omid:
     *  Germany, do NOT change country). Retry the same country with
     *  fresh server sets and longer timeouts; never fall back to
     *  another country. */
    private suspend fun startPsiphon(upstreamUrl: String?): Boolean {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val chosen = prefs.getString("psiphon_region", "") ?: ""
        val lastGood = prefs.getString("psiphon_last_region", "") ?: ""
        val region = chosen.ifBlank { lastGood }
        LogBus.log(LogSource.PSIPHON,
            "کشور سایفون ثابت می‌ماند: " +
                (if (region.isBlank()) "سریع‌ترین" else region) +
                " — کشور عوض نمی‌شود؛ همان کشور با سرورهای تازه تکرار می‌شود")
        val reasons = mutableListOf<String>()
        val viaProxy = firstHopProxy != null
        // Bounded so a dead Aether path is abandoned and the next
        // retry takes a different path: 240+240+300s burned ~13
        // minutes per path, so on Irancell the output looked like
        // it would never connect (Omid 2027-01-01).
        val timeouts = if (viaProxy) listOf(120_000L, 120_000L, 180_000L)
            else listOf(120_000L, 120_000L, 180_000L)
        for ((i, timeoutMs) in timeouts.withIndex()) {
            LogBus.log(LogSource.PSIPHON,
                "تلاش سایفون ${i + 1}/${timeouts.size}: کشور=" +
                    (if (region.isBlank()) "سریع‌ترین" else region) +
                    " مهلت=${timeoutMs / 1000} ثانیه")
            val (ok, reason) = startPsiphonAttempt(upstreamUrl, region, timeoutMs)
            if (ok) {
                if (region.isNotBlank()) prefs.edit()
                    .putString("psiphon_last_region", region).apply()
                LogBus.log(LogSource.PSIPHON,
                    "سایفون وصل شد: کشور=" +
                        (if (region.isBlank()) "سریع‌ترین" else region))
                return true
            }
            reasons += "تلاش ${i + 1}: $reason"
            LogBus.log(LogSource.PSIPHON,
                "سایفون ${region.ifBlank { "سریع‌ترین" }} ناموفق — دلیل: $reason؛ " +
                    "همان کشور دوباره با سرور تازه…")
            runCatching { psiphon?.stop() }; psiphon = null
            psiphonConnected = false; psiphonSocksPort = 0
            delay(3_000)
        }
        LogBus.log(LogSource.PSIPHON,
            "سایفون ${region.ifBlank { "fastest" }} بعد از ${timeouts.size} تلاش وصل نشد: " +
                reasons.joinToString(" | "))
        return false
    }

    private suspend fun startPsiphonAttempt(
        upstreamUrl: String?, region: String, timeoutMs: Long,
    ): Pair<Boolean, String> {
        psiphonConnected = false
        psiphonSocksPort = 0
        var lastDiag = ""
        var upstreamError = ""
        var connectedRegion = ""
        var availableRegions = ""
        val entries = runCatching {
            assets.open("psiphon_server_entries.txt").bufferedReader().readText()
        }.getOrDefault("")
        if (entries.isBlank()) {
            LogBus.log(LogSource.PSIPHON,
                "لیست سرور داخلی سایفون نیست؛ از لیست راه دور سایفون استفاده می‌شود")
        }
        val dir = File(filesDir, "psiphon").apply { mkdirs() }
        val config = org.json.JSONObject()
            .put("PropagationChannelId", "FFFFFFFFFFFFFFFF")
            .put("SponsorId", "FFFFFFFFFFFFFFFF")
            .put("ClientVersion", "1")
            .put("DataRootDirectory", dir.absolutePath)
            .put("ServerEntrySignaturePublicKey",
                "sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA=")
            .put("RemoteServerListSignaturePublicKey",
                "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM=")
            .put("RemoteServerListUrl",
                "https://s3.amazonaws.com//psiphon/web/mjr4-p23r-puwl/server_list_compressed")
            .put("LocalSocksProxyPort", PSIPHON_SOCKS_PORT)
            .put("DisableLocalHTTPProxy", true)
            // 0 = never halt the controller: after a tunnel drops
            // (~5 min in build 111) Psiphon must keep re-establishing
            // the SAME region itself instead of exiting. Our own
            // attempt deadline above still bounds initial connect.
            .put("EstablishTunnelTimeoutSeconds", 0)
            // 32 parallel workers through one MASQUE hop overload it;
            // 16 is plenty. Pool of 3 tunnels: if one DE server dies,
            // traffic multiplexes over the others without a drop.
            // Through an HTTP/proxy first hop, 16 workers x 3
            // tunnels flood it with CONNECTs and servers stall;
            // fewer parallel dials connect far better there.
            .put("ConnectionWorkerPoolSize",
                if (upstreamUrl?.contains(":${FirstHopProxy.BRIDGE_PORT}") == true) 8 else 16)
            .put("TunnelPoolSize",
                if (upstreamUrl?.contains(":${FirstHopProxy.BRIDGE_PORT}") == true) 2 else 3)
            // Explicit SSH keepalive (1-2 min) so idle NAT/MASQUE
            // mappings are refreshed before they expire.
            .put("DisablePeriodicSshKeepAlive", false)
            .put("EmitDiagnosticNotices", true)
        if (region.isNotBlank()) {
            config.put("EgressRegion", region)
            LogBus.log(LogSource.PSIPHON, "کشور خروجی سایفون: $region")
        } else {
            LogBus.log(LogSource.PSIPHON, "کشور خروجی سایفون: سریع‌ترین (خودکار)")
        }
        if (!upstreamUrl.isNullOrBlank()) {
            config.put("UpstreamProxyURL", upstreamUrl)
            // Chained through a proxy (HTTP/Aether SOCKS5): QUIC
            // tunnel protocols are UDP and cannot cross it; trying
            // them makes Psiphon servers stall/fail. TCP protocols
            // only (same list CluvexStudio Aether uses chained).
            config.put("LimitTunnelProtocols", org.json.JSONArray(listOf(
                "FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH",
                "UNFRONTED-MEEK-HTTPS-OSSH",
                "UNFRONTED-MEEK-SESSION-TICKET-OSSH",
                "UNFRONTED-MEEK-OSSH",
                "SSH", "OSSH", "TLS-OSSH",
            )))
            config.put("DisableTactics", true)
            LogBus.log(LogSource.PSIPHON,
                "سایفون از داخل هاپ اول وصل می‌شود: $upstreamUrl (فقط پروتکل‌های TCP، بدون QUIC)")
        }
        val host = object : ca.psiphon.PsiphonTunnel.HostService {
            override fun getContext(): android.content.Context = this@WolfVpnService
            override fun getPsiphonConfig(): String = config.toString()
            override fun onDiagnosticMessage(message: String) {
                if (message.isNotBlank()) lastDiag = message.take(300)
                LogBus.log(LogSource.PSIPHON, message)
            }
            override fun onListeningSocksProxyPort(port: Int) {
                psiphonSocksPort = port
                LogBus.log(LogSource.PSIPHON, "SOCKS محلی سایفون روی پورت $port")
            }
            override fun onConnected() {
                psiphonConnected = true
                LogBus.log(LogSource.PSIPHON, "سایفون وصل شد")
            }
            override fun onUpstreamProxyError(message: String) {
                upstreamError = message.take(300)
                LogBus.log(LogSource.PSIPHON, "خطای پروکسی بالادستی (هاپ اول): $message")
            }
            override fun onAvailableEgressRegions(regions: MutableList<String>) {
                availableRegions = regions.joinToString(",")
                LogBus.log(LogSource.PSIPHON,
                    "کشورهای موجود سایفون: $availableRegions")
                if (region.isNotBlank() && region !in regions) {
                    LogBus.log(LogSource.PSIPHON,
                        "هشدار: $region در کشورهای موجود سایفون نیست؛ بعد از این تلاش کشور بعدی خودکار امتحان می‌شود")
                }
                getSharedPreferences("settings", MODE_PRIVATE).edit()
                    .putString("psiphon_regions", availableRegions).apply()
            }
            override fun onConnectedServerRegion(region: String) {
                connectedRegion = region
                LogBus.log(LogSource.PSIPHON, "کشور سرور سایفون: $region")
                if (region.isNotBlank()) {
                    getSharedPreferences("settings", MODE_PRIVATE).edit()
                        .putString("psiphon_last_region", region).apply()
                }
            }
            override fun onExiting() {
                psiphonConnected = false
                LogBus.log(LogSource.PSIPHON, "سایفون در حال خروج است")
            }
        }
        return try {
            val tunnel = ca.psiphon.PsiphonTunnel.newPsiphonTunnel(host)
            psiphon = tunnel
            tunnel.startTunneling(entries)
            val startedAt = System.currentTimeMillis()
            val deadline = startedAt + timeoutMs
            var connectedSince = 0L
            var probeFailures = 0
            var lastProgressLog = startedAt
            while (System.currentTimeMillis() < deadline) {
                if (psiphonConnected && psiphonSocksPort > 0) {
                    if (connectedSince == 0L) connectedSince = System.currentTimeMillis()
                    val ms = SocksProbe.probe(psiphonSocksPort, timeoutMs = 8_000)
                    if (ms != null) {
                        LogBus.log(LogSource.PSIPHON,
                            "تست ترافیک واقعی از سایفون موفق (${ms}ms) کشور=" +
                                connectedRegion.ifBlank { region.ifBlank { "fastest" } })
                        return true to "ok"
                    }
                    probeFailures++
                    LogBus.log(LogSource.PSIPHON,
                        "سایفون وصل گزارش شد ولی تست ترافیک رد شد ($probeFailures)؛ ادامه تلاش…")
                    // Connected but carrying no traffic is an unstable
                    // server: move to the next country instead of
                    // burning the whole deadline.
                    if (probeFailures >= 3 &&
                        System.currentTimeMillis() - connectedSince > 75_000) {
                        return false to "متصل شد ولی ترافیک واقعی رد نشد " +
                            "(سرور ناپایدار، probe=$probeFailures)"
                    }
                }
                val now = System.currentTimeMillis()
                if (now - lastProgressLog >= 30_000) {
                    lastProgressLog = now
                    LogBus.log(LogSource.PSIPHON,
                        "در حال تلاش سایفون ${region.ifBlank { "fastest" }}: " +
                            "${(now - startedAt) / 1000}/${timeoutMs / 1000} ثانیه، " +
                            "connected=$psiphonConnected socks=$psiphonSocksPort" +
                            if (lastDiag.isNotBlank()) " آخرین پیام: $lastDiag" else "")
                }
                delay(2_000)
            }
            val reason = when {
                upstreamError.isNotBlank() ->
                    "خطای هاپ اول/پروکسی بالادستی: $upstreamError"
                region.isNotBlank() && availableRegions.isNotBlank() &&
                    region !in availableRegions.split(",") ->
                    "$region در لیست کشورهای موجود سایفون نبود ($availableRegions)"
                psiphonConnected ->
                    "متصل شد ولی تست ترافیک در مهلت موفق نشد (probe=$probeFailures)"
                psiphonSocksPort == 0 ->
                    "SOCKS محلی سایفون بالا نیامد؛ آخرین پیام: ${lastDiag.ifBlank { "—" }}"
                else ->
                    "در ${timeoutMs / 1000} ثانیه وصل نشد؛ آخرین پیام: ${lastDiag.ifBlank { "—" }}"
            }
            LogBus.log(LogSource.PSIPHON, "دلیل ناموفق شدن سایفون: $reason")
            false to reason
        } catch (e: Throwable) {
            val reason = "شروع سایفون ناموفق: ${e.message}"
            LogBus.log(LogSource.PSIPHON, reason)
            false to reason
        }
    }

    // ---- Tor engine (instead of Xray) ----

    private fun startTor(
        proxy: ProxySettings?, bridgeOverride: String? = null,
        regionOverride: String? = null,
    ) {
        val dir = File(filesDir, "tor").apply { mkdirs() }
        val torrc = File(dir, "torrc")
        val upstream = when {
            proxy == null -> "Socks5Proxy 127.0.0.1:$aetherPort\n"
            proxy.type != "socks5" && !proxy.useTls ->
                "HTTPSProxy ${proxy.host}:${proxy.port}\n" +
                    if (proxy.user.isNotBlank())
                        "HTTPSProxyAuthenticator ${proxy.user}:${proxy.pass}\n" else ""
            proxy.type == "socks5" && proxy.socksVersion == "5" && !proxy.useTls ->
                "Socks5Proxy ${proxy.host}:${proxy.port}\n" +
                    if (proxy.user.isNotBlank())
                        "Socks5ProxyUsername ${proxy.user}\n" +
                        "Socks5ProxyPassword ${proxy.pass}\n" else ""
            else -> "Socks5Proxy 127.0.0.1:${FirstHopProxy.BRIDGE_PORT}\n"
        }
        val torRegion = regionOverride
            ?: getSharedPreferences("settings", MODE_PRIVATE)
                .getString("tor_region", "") ?: ""
        val exitNodes = if (torRegion.isNotBlank()) {
            LogBus.log(LogSource.TOR, "کشور خروجی تور: $torRegion")
            "ExitNodes {$torRegion}\nStrictNodes 0\n"
        } else {
            LogBus.log(LogSource.TOR, "کشور خروجی تور: خودکار (سریع‌ترین مسیر)")
            ""
        }
        // Bridges: through Aether, Tor guards should be reachable
        // without bridges, but WARP exit + guard filtering can stall
        // bootstrap; built-in PT bridges are the fallback Omid asked
        // for. PT binary is lyrebird (obfs4/meek_lite/snowflake/webtunnel),
        // built in CI as liblyrebird.so. The PT must also go through
        // the first hop, hence the socks5 proxy in the plugin line.
        val torBridge = bridgeOverride
            ?: getSharedPreferences("settings", MODE_PRIVATE)
                .getString("tor_bridge", "none") ?: "none"
        val bridgeLines = when (torBridge) {
            "obfs4" -> listOf(
                "obfs4 192.95.36.142:443 CDF2E852BF539B82BD10E27E9115A31734E378C2 cert=qUVQ0srL1JI/vO6V6m/24anYXiJD3QP2HgzUKQtQ7GRqqUvs7P+tG43RtAqdhLOALP7DJQ iat-mode=1",
                "obfs4 51.222.13.177:80 5EDAC3B810E12B01F6FD8050D2FD3E277B289A08 cert=2uplIpLQ0q9+0qMFrK5pkaYRDOe460LL9WHBvatgkuRr/SL31wBOEupaMMJ6koRE6Ld0ew iat-mode=0",
                "obfs4 209.148.46.65:443 74FAD13168806246602538555B5521A0383A1875 cert=ssH+9rP8dG2NLDN2XuFw63hIO/9MNNinLmxQDpVa+7kTOa9/m+tGWT1SmSYpQ9uTBGa6Hw iat-mode=0",
                "obfs4 45.145.95.6:27015 C5B7CD6946FF10C5B3E89691A7D3F2C122D2117C cert=TD7PbUO0/0k6xYHMPW3vJxICfkMZNdkRrb63Zhl5j9dW3iRGiCx0A7mPhe5T2EDzQ35+Zw iat-mode=0",
            )
            "webtunnel" -> getSharedPreferences("settings", MODE_PRIVATE)
                .getString("tor_webtunnel_bridges", "")!!.lines()
                .map { it.trim().removePrefix("Bridge ").trim() }
                .filter { it.startsWith("webtunnel ") && it.contains("url=https://") }
                .also {
                    if (it.isEmpty()) LogBus.log(LogSource.TOR,
                        "WebTunnel: خط پل نیست؛ از @GetBridgesBot با /webtunnel بگیر و در خروجی بچسبان")
                }
            "snowflake" -> listOf(
                "snowflake 192.0.2.3:80 2B280B23E1107BB62ABFC40DDCC8824814F80A72 fingerprint=2B280B23E1107BB62ABFC40DDCC8824814F80A72 url=https://1098762253.rsc.cdn77.org/ fronts=www.cdn77.com,www.phpmyadmin.net ice=stun:stun.l.google.com:19302,stun:stun.antisip.com:3478,stun:stun.bluesip.net:3478,stun:stun.dus.net:3478,stun:stun.epygi.com:3478 utls-imitate=hellorandomizedalpn",
                "snowflake 192.0.2.4:80 8838024498816A039FCBBAB14E6F40A0843051FA fingerprint=8838024498816A039FCBBAB14E6F40A0843051FA url=https://1098762253.rsc.cdn77.org/ fronts=www.cdn77.com,www.phpmyadmin.net ice=stun:stun.l.google.com:19302,stun:stun.antisip.com:3478,stun:stun.bluesip.net:3478,stun:stun.dus.net:3478,stun:stun.epygi.com:3478 utls-imitate=hellorandomizedalpn",
            )
            "meek" -> listOf(
                "meek_lite 192.0.2.20:80 97700DFE9F483596DDA6264C4D7DF7641E1E39CE url=https://meek.azureedge.net/ front=ajax.aspnetcdn.com",
            )
            else -> emptyList()
        }
        val ptBin = File(applicationInfo.nativeLibraryDir, "liblyrebird.so")
        val bridges = if (bridgeLines.isNotEmpty() && ptBin.exists()) {
            LogBus.log(LogSource.TOR, "پل تور: $torBridge")
            buildString {
                append("UseBridges 1\n")
                // Correct torrc syntax is
                // "ClientTransportPlugin <transports> exec <path>".
                // The old line inserted "socks5 127.0.0.1:<port>"
                // before exec, which Tor rejects, so every bridge
                // attempt (WebTunnel/Snowflake/obfs4/meek) died.
                // The upstream first hop is given by the
                // Socks5Proxy/HTTPSProxy directive below; Tor
                // passes it to the PT as TOR_PT_PROXY, so the
                // bridge connection also leaves via the input
                // server (Aether/HTTP), never direct.
                append("ClientTransportPlugin obfs4,meek_lite,snowflake,webtunnel exec ${ptBin.absolutePath}\n")
                bridgeLines.forEach { append("Bridge $it\n") }
            }
        } else {
            if (bridgeLines.isNotEmpty())
                LogBus.log(LogSource.TOR, "هشدار: liblyrebird.so نیست؛ بدون پل")
            else LogBus.log(LogSource.TOR, "پل تور: ندارد (مستقیم از هاپ اول)")
            ""
        }
        // Stale guard pinning from a failed bootstrap can keep Tor
        // retrying unreachable guards forever; drop state, keep cache.
        runCatching { File(dir, "state").delete() }
        runCatching { File(dir, "lock").delete() }
        // GeoIP data: without it ExitNodes {us} cannot resolve and
        // country selection silently fails.
        val geoLines = buildString {
            for ((asset, opt) in listOf("geoip" to "GeoIPFile",
                    "geoip6" to "GeoIPv6File")) {
                val f = File(dir, asset)
                if (!f.exists() || f.length() == 0L) {
                    runCatching {
                        assets.open(asset).use { input ->
                            f.outputStream().use { input.copyTo(it) }
                        }
                    }
                }
                if (f.exists() && f.length() > 0) {
                    append("$opt ${f.absolutePath}\n")
                } else {
                    LogBus.log(LogSource.TOR, "هشدار: فایل $asset نیست")
                }
            }
        }
        val torrcText = bridges + exitNodes + geoLines +
            "SocksPort 127.0.0.1:$TOR_SOCKS_PORT\n" +
                "DataDirectory ${dir.absolutePath}\n" +
                "ClientOnly 1\n" +
                // First hop (Aether/WARP) is IPv4; IPv6 guard attempts
                // through it stall bootstrap.
                "ClientUseIPv4 1\n" +
                "ClientUseIPv6 0\n" +
                "CircuitBuildTimeout ${if (proxy != null) 30 else 60}\n" +
                "LearnCircuitBuildTimeout 0\n" +
                "Log notice stdout\n" +
                upstream
        torrc.writeText(torrcText)
        LogBus.log(LogSource.TOR, "torrc:\n" + torrcText.replace(
            Regex("(?i)(password|authenticator) \\S+"), "$1 ***"))
        LogBus.log(LogSource.TOR, "شروع تور؛ هاپ اول: " +
            (proxy?.let { "${it.type.uppercase()} ${it.host}:${it.port}" }
                ?: "Aether SOCKS5"))
        val bin = File(applicationInfo.nativeLibraryDir, "libtor.so")
        LogBus.log(LogSource.TOR,
            "libtor: ${bin.absolutePath} exists=${bin.exists()} size=${bin.length()}")
        tor = CoreProcess(
            source = LogSource.TOR,
            command = listOf(bin.absolutePath, "-f", torrc.absolutePath),
            workDir = dir,
            env = mapOf("HOME" to dir.absolutePath,
                "TMPDIR" to cacheDir.absolutePath),
        ).also { it.start(scope) }
    }

    /** Poll a real SOCKS5 traffic test until success, death, or deadline. */
    private suspend fun awaitTraffic(
        socksPort: Int,
        timeoutMs: Long,
        earlyAbort: () -> Boolean = { false },
        probeTimeoutMs: Int = 4_000,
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
            val ms = SocksProbe.probe(socksPort, timeoutMs = probeTimeoutMs)
            if (ms != null) {
                LogBus.log(LogSource.SYSTEM, "تست ترافیک واقعی روی پورت $socksPort موفق (${ms}ms)")
                return true
            }
            delay(1_000)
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

    /**
     * Start one Aether attempt and return its process. [bindPort] differs
     * for the Settings endpoint scan so it never collides with a live
     * tunnel; [useFixedPeer]=false forces a fresh scan (Find Best
     * Endpoint) instead of reusing the pinned endpoint; [quickReconnect]
     * false forces rescanning instead of the cached last-good gateway.
     */
    private fun startAether(
        protocol: String,
        scan: String,
        sni: String,
        transport: String,
        fragment: Boolean,
        bindPort: Int = XrayConfig.AETHER_SOCKS_PORT,
        useFixedPeer: Boolean = true,
        quickReconnect: Boolean? = null,
        noizeOverride: String? = null,
        peerOverride: String? = null,
        nat64Override: String? = null,
        ipVersion: Int = 4,
    ): CoreProcess {
        val dir = File(filesDir, "aether").apply { mkdirs() }
        val bin = File(applicationInfo.nativeLibraryDir, "libaether.so")
        // MASQUE H3 is what actually connects for Omid (MCI+Irancell);
        // Gool's outer hop is forced to H3 so an H2/Nothing setting
        // cannot break it. Plain MASQUE keeps the user's choice.
        val effTransport = if (protocol == "gool" && transport != "h2") "h3" else transport
        val protocolFlag = when (protocol) {
            "wg" -> "--wg"
            "gool" -> "--gool"
            "gool-classic" -> "--gool-classic"
            else -> "--masque"
        }
        // turbo stops at the first handshake that answers, which on
        // Irancell is often a gateway that then carries no data; the
        // WireGuard-family protocols need at least balanced so several
        // candidates are compared. MASQUE keeps the user's choice.
        val scanFlag = when {
            scan !in listOf("turbo", "balanced", "thorough", "stealth", "ironclad") -> "balanced"
            protocol != "masque" && scan == "turbo" -> "balanced"
            else -> scan
        }
        // Explicit obfuscation profile per protocol family so no
        // interactive prompt is left unanswered. WireGuard handshakes
        // are fingerprinted on Irancell, so WG/Classic use the heavy
        // "aggressive" profile (guide example for strict networks);
        // MASQUE/Gool keep "firewall" (recommended for Iran).
        val noize = noizeOverride ?: if (protocol == "masque" || protocol == "gool") "firewall" else "aggressive"
        val command = mutableListOf(
            bin.absolutePath,
            protocolFlag, "--scan", scanFlag, "-$ipVersion",
            "--noize", noize,
            "--bind", "127.0.0.1:$bindPort",
        )
        if (protocol == "wg" || protocol == "gool-classic") {
            command += listOf("--keepalive", "5")
        }
        // --fragment fragments the WARP API registration ClientHello
        // for EVERY protocol (guide), plus the MASQUE H2 carrier.
        // Registration to api.devices.cloudflare.com is exactly where
        // WG/Gool identity creation timed out on Irancell, so this is
        // on by default and independent of the H2/H3 choice.
        val useFragment = fragment &&
            (effTransport == "h2" || protocol == "wg" || protocol == "gool-classic")
        if (useFragment) command += "--fragment"
        // SNI only applies to MASQUE transports (plain MASQUE and Gool's
        // outer MASQUE hop); WireGuard has no TLS ClientHello.
        if (protocol == "masque" || protocol == "gool") {
            if (sni.isNotBlank()) command += listOf("--masque-sni", sni)
            if (effTransport == "h2") command += "--h2"
            // HTTP/3 initiator (White Aether opener): STUN / QUIC v2
            // packet before the handshake so DPI sees a call-like UDP
            // flow. auto = both (Aether default).
            val opener = getSharedPreferences("settings", MODE_PRIVATE)
                .getString("aether_opener", "auto") ?: "auto"
            if (effTransport == "h3" && opener in
                listOf("auto", "stun", "quic-v2", "off")) {
                command += listOf("--opener", opener)
            }
        }
        // NAT64 is ONLY for Gool (WG-over-MASQUE). In Fast/MASQUE,
        // WireGuard, Classic etc. it is auto-disabled for this
        // attempt regardless of the saved setting, and logged.
        val savedNat64 = getSharedPreferences("settings", MODE_PRIVATE)
            .getString("aether_nat64", "auto") ?: "auto"
        if (protocol == "gool") {
            val nat64 = if (engine == "psiphon") "off"
                else nat64Override ?: savedNat64
            if (nat64 in listOf("auto", "off", "US", "GB", "NL", "FI")) {
                command += listOf("--nat64", nat64)
                LogBus.log(LogSource.SYSTEM, "NAT64 روی Gool: $nat64")
            }
        } else if (savedNat64 != "off") {
            LogBus.log(LogSource.SYSTEM,
                "NAT64 ($savedNat64) فقط برای Gool است؛ در ${protocolName(protocol)} خودکار خاموش شد")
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
        val peer = peerOverride?.let { validPeer(it) } ?: if (useFixedPeer) {
            validPeer(prefs.getString(peerKey, "") ?: "")
        } else {
            null
        }
        if (peer != null) {
            command += listOf(
                if (protocol == "masque" || protocol == "gool") "--peer" else "--wg-peer",
                peer,
            )
            LogBus.log(LogSource.SYSTEM, "اندپوینت ثابت Aether: $peer")
        }
        // Gool Classic with no fixed outer hop: AETHER_WIW_PEERS=auto
        // (env, below) scans both hops. Passing "auto" as the
        // --wiw-peers FLAG value is invalid (it expects outer,inner)
        // and made Classic exit immediately.
        LogBus.log(
            LogSource.SYSTEM,
            "مرحله Aether/${protocolName(protocol)}: هویت=" +
                (if (identityExists(protocol)) "موجود" else "نیست (ثبت‌نام لازم)") +
                " اسکن=$scanFlag نویز=$noize فرگمنت=$useFragment ترنسپورت=$effTransport پورت=$bindPort",
        )
        LogBus.log(
            LogSource.SYSTEM,
            "Aether cmd: ${command.drop(1).joinToString(" ")}",
        )
        val quick = quickReconnect ?: !prefs.getBoolean("aether_find_best", false)
        if (quickReconnect == null && prefs.getBoolean("aether_find_best", false)) {
            prefs.edit().putBoolean("aether_find_best", false).apply()
        }
        command += if (quick) "--quick-reconnect" else "--no-quick-reconnect"
        migrateIdentityFiles(dir)
        val env = mutableMapOf(
            "HOME" to dir.absolutePath,
            "TMPDIR" to cacheDir.absolutePath,
            // Env equivalents suppress every interactive question and
            // pin identity/config files inside the persisted app data
            // dir, so WG/MASQUE/Gool identities survive restarts and
            // registration happens only once.
            "AETHER_PROTOCOL" to if (protocol == "gool-classic") "gool" else protocol,
            "AETHER_SCAN" to scanFlag,
            "AETHER_IP" to ipVersion.toString(),
            "AETHER_NOIZE" to noize,
            "AETHER_CONFIG" to File(dir, "aether.toml").absolutePath,
            "AETHER_WG_CONFIG" to File(dir, "aether.toml").absolutePath,
            "AETHER_MASQUE_CONFIG" to File(dir, "aether-masque.toml").absolutePath,
        )
        if (protocol == "gool-classic") {
            env["AETHER_GOOL_MODE"] = "classic"
            if (peer == null) env["AETHER_WIW_PEERS"] = "auto"
        }
        if (useFragment) env["AETHER_MASQUE_H2_FRAGMENT"] = "1"
        // WG tunnel was declared dead after 11.1s without peer data
        // (188.114.97.1:4500) even though it had validated; give the
        // peer a longer stale window and validate longer. Keepalive
        // is 5s (above), inside this window.
        env["AETHER_WG_STALE_SECS"] = "45"
        env["AETHER_WG_VALIDATE_SECS"] = "20"
        if (protocol == "masque" || protocol == "gool") {
            if (sni.isNotBlank()) env["AETHER_MASQUE_SNI"] = sni
            // Nothing: set no transport env at all -> Aether default.
            if (effTransport == "h2") {
                env["AETHER_MASQUE_HTTP2"] = "1"
            } else if (effTransport == "h3") {
                env["AETHER_MASQUE_HTTP2"] = "0"
            }
        }
        return CoreProcess(
            source = LogSource.AETHER,
            command = command,
            workDir = dir,
            env = env,
        ).also { it.start(scope) }
    }

    /** Earlier builds pointed AETHER_WG_CONFIG at aether-wg.toml; the
     *  documented WG identity file is aether.toml. Copy the old file
     *  over once so a registered identity is not thrown away (a fresh
     *  registration is what Irancell blocks). */
    private fun migrateIdentityFiles(dir: File) {
        runCatching {
            val legacy = File(dir, "aether-wg.toml")
            val current = File(dir, "aether.toml")
            if (legacy.exists() && legacy.length() > 0 && !current.exists()) {
                legacy.copyTo(current)
                LogBus.log(LogSource.SYSTEM, "هویت WireGuard قبلی به aether.toml منتقل شد")
            }
        }
    }

    /** Auto-detect operator: Irancell (43235) vs MCI (43211).
     *  No permission needed for operator name/code. Unknown/Wi-Fi
     *  keeps the existing MCI-proven order. */
    private fun detectOperator(): String {
        return try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE)
                as? TelephonyManager ?: return "unknown"
            val code = tm.networkOperator.orEmpty() +
                " " + tm.simOperator.orEmpty()
            val name = (tm.networkOperatorName.orEmpty() + " " +
                tm.simOperatorName.orEmpty()).lowercase()
            when {
                "43235" in code || "irancell" in name ||
                    "mtn" in name || "ایرانسل" in name -> "irancell"
                "43211" in code || "mci" in name ||
                    "hamrah" in name || "همراه" in name -> "mci"
                else -> "unknown"
            }
        } catch (e: Exception) { "unknown" }
    }

    private fun identityExists(protocol: String): Boolean {
        // ALL required identity files must exist. The old any() check
        // saw the (working) MASQUE identity and skipped Gool
        // pre-registration, so Gool registered through the tunnel
        // and hung there. Classic needs primary+secondary too.
        val dir = File(filesDir, "aether")
        fun ok(name: String) = File(dir, name).let { it.exists() && it.length() > 0 }
        return when (protocol) {
            "masque" -> ok("aether-masque.toml")
            "gool" -> ok("aether-masque.toml") && ok("aether-masque-gool.toml")
            "gool-classic" -> (ok("aether.toml") || ok("aether-wg.toml")) &&
                ok("aether-secondary.toml")
            else -> ok("aether.toml") || ok("aether-wg.toml")
        }
    }

    /**
     * Run `aether --register all --fragment` once (90s cap) to create
     * WG/Gool identities directly. Gool otherwise registers through
     * the MASQUE tunnel and hangs there on Irancell. Failure is logged
     * and the normal attempt still runs (Aether retries internally).
     */
    private suspend fun registerIdentities(protocol: String = "wg") {
        val dir = File(filesDir, "aether").apply { mkdirs() }
        migrateIdentityFiles(dir)
        val bin = File(applicationInfo.nativeLibraryDir, "libaether.so")
        val registerSet = when (protocol) {
            "gool" -> "gool"
            "gool-classic" -> "gool-classic"
            "masque" -> "masque"
            else -> "wg"
        }
        LogBus.log(
            LogSource.SYSTEM,
            "ثبت هویت Aether قبل از اتصال (--register $registerSet --fragment)…",
        )
        val proc = CoreProcess(
            source = LogSource.AETHER,
            command = listOf(bin.absolutePath, "--register", registerSet, "--fragment"),
            workDir = dir,
            env = mapOf(
                "HOME" to dir.absolutePath,
                "TMPDIR" to cacheDir.absolutePath,
                "AETHER_CONFIG" to File(dir, "aether.toml").absolutePath,
                "AETHER_WG_CONFIG" to File(dir, "aether.toml").absolutePath,
                "AETHER_MASQUE_CONFIG" to File(dir, "aether-masque.toml").absolutePath,
                "AETHER_MASQUE_H2_FRAGMENT" to "1",
            ),
        ).also { it.start(scope) }
        if (!proc.awaitExit(180_000)) {
            LogBus.log(LogSource.SYSTEM, "ثبت هویت در ۱۸۰ ثانیه تمام نشد؛ ادامه با تلاش عادی")
            proc.stop()
        } else {
            LogBus.log(
                LogSource.SYSTEM,
                "ثبت هویت تمام شد؛ فایل‌ها: " +
                    (dir.listFiles()?.joinToString { it.name } ?: "-"),
            )
        }
    }

    // ---------------- Find Best Endpoint (Settings) ----------------

    /**
     * Immediately run a real Aether scan/connect attempt for the chosen
     * protocol on a side port, streaming progress to Settings via
     * [endpointScan]. On a successful real-traffic probe the endpoint
     * Aether actually used is parsed from its log/cache, written into
     * the matching endpoint field (persisted) and shown. Failure shows
     * the reason. Never a silent no-op.
     */
    private fun findBestEndpoint(requested: String) {
        if (scanJob?.isActive == true) return
        // "auto": one tap finds BOTH endpoints — MASQUE and
        // WireGuard — and fills both fields (Omid's request).
        val protocols = when (requested) {
            "auto" -> listOf("masque", "wg")
            "wg", "gool-classic" -> listOf("wg")
            else -> listOf("masque")
        }
        scanJob = scope.launch {
            try {
                val found = mutableListOf<String>()
                // Strictly sequential, never together: MASQUE scan
                // runs to completion (process stopped) first, only
                // then WireGuard starts. Separate phase messages so
                // the two results never get confused in the UI.
                for ((i, protocol) in protocols.withIndex()) {
                    val phase = if (protocols.size > 1)
                        "مرحله ${i + 1} از ${protocols.size}: ${protocolName(protocol)}" else null
                    if (phase != null) {
                        _endpointScan.value = EndpointScanState(
                            running = true, protocol = protocol,
                            message = "$phase — در حال اسکن…",
                        )
                        LogBus.log(LogSource.SYSTEM, "اندپوینت خودکار: $phase شروع شد")
                    }
                    if (scanEndpointOnce(protocol, phase)) {
                        found += protocolName(protocol)
                    }
                    scanProcess?.stop(); scanProcess = null
                    if (phase != null) LogBus.log(LogSource.SYSTEM,
                        "اندپوینت خودکار: $phase تمام شد")
                    if (i < protocols.lastIndex) delay(1_500)
                }
                if (protocols.size > 1) {
                    _endpointScan.value = _endpointScan.value.copy(
                        running = false,
                        message = if (found.size == 2)
                            "تمام شد ✓ اول MASQUE، بعد WireGuard اسکن شد و هر اندپوینت در فیلد خودش ذخیره شد"
                        else if (found.size == 1)
                            "فقط اندپوینت ${found[0]} پیدا شد؛ دیگری روی این شبکه جواب نداد"
                        else
                            "هیچ اندپوینتی پیدا نشد؛ شبکه/اپراتور را عوض کن و دوباره بزن",
                    )
                }
            } finally {
                scanProcess?.stop(); scanProcess = null
                if (!_state.value.isUp && !_state.value.isBusy) {
                    stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                }
            }
        }
    }

    private suspend fun scanEndpointOnce(
        protocol: String, phase: String? = null, quick: Boolean = false,
        keepAliveOnSuccess: Boolean = false,
    ): Boolean {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val scan = if (protocol == "wg") "thorough" else "ironclad"
        val sni = SniCatalog.pool(prefs.getString("aether_sni", "") ?: "").firstOrNull() ?: "chatgpt.com"
        // Quick (Auto-on-connect) scan is explicit MASQUE H3 like
        // Fast mode; transport=auto left Aether on its default with
        // no opener, unlike the manual modes that connect.
        val transport = if (quick) "h3" else prefs.getString("aether_transport", "auto")
            ?.takeIf { it in listOf("auto", "h2", "h3", "none") } ?: "auto"
        val fragment = prefs.getBoolean("aether_fragment", false) || protocol == "wg"
        _endpointScan.value = EndpointScanState(
            running = true, protocol = protocol,
            message = (if (phase != null) "$phase\n" else "") + "در حال اسکن ${protocolName(protocol)} برای بهترین اندپوینت… ($scan، ممکن است چند دقیقه طول بکشد)",
        )
        LogBus.log(LogSource.SYSTEM, "Find Best Endpoint: شروع اسکن ${protocolName(protocol)}")
        var keepScanAlive = false
        run {
            val startedAt = System.currentTimeMillis()
            val logBaseline = LogBus.lines.value
            try {
                if (!identityExists(protocol)) {
                    _endpointScan.value = _endpointScan.value.copy(
                        message = "هویت ${protocolName(protocol)} هنوز ثبت نشده؛ اول ثبت‌نام با فرگمنت TLS انجام می‌شود…",
                    )
                    LogBus.log(
                        LogSource.SYSTEM,
                        "Find Best Endpoint: هویت ${protocolName(protocol)} نیست؛ ثبت‌نام WARP با --fragment",
                    )
                    registerIdentities(protocol)
                }
                // WireGuard: sequential stages, not one attempt.
                // Aether's own scan tries ~54 UDP ports (2408, 500,
                // 1701, 4500, ...) but NOT 53/123/443, so forced-peer
                // stages cover those on known WARP seed IPs. Scan
                // mode and noize profile also vary per stage.
                data class Stage(
                    val label: String, val scan: String,
                    val noize: String?, val peer: String?,
                    val timeoutMs: Long,
                    val transport: String? = null,
                    val sniOverride: String? = null,
                    val ipVersion: Int = 4,
                    val protocolOverride: String? = null,
                )
                val sniPool = SniCatalog.pool(prefs.getString("aether_sni", "") ?: "")
                fun sniAt(i: Int) = sniPool.getOrElse(i) { sni }
                // Irancell: Aether tries H2 and
                // H3 paths until one answers; Cluvex guide says H2
                // when UDP/QUIC is throttled and the heavier "gfw"
                // noize when "firewall" fails. The old scan was two
                // short stages, one SNI, one noize, then gave up.
                // H2 balanced stays first exactly as before so
                // MCI (where it works) is not regressed. Only the
                // H3 turbo stage timeout covers Aether's own 45s
                // scan budget: killing turbo at 15s on a slow
                // Irancell link restarted hunting before deep
                // verification could finish (log 2027-01-01:
                // balanced 2100 candidates, no clean endpoint,
                // then turbo).
                val masqueStagesBase = listOf(
                    Stage("H2 + فرگمنت (chatgpt.com)", "balanced", "firewall", null, 18_000, "h2", sniAt(0)),
                    // Aether on Irancell connected via
                    // IPv6 + H2 (Omid 2027-01-01). Second stage:
                    // IPv4 H2 first keeps MCI exactly as before.
                    Stage("IPv6 + H2 + فرگمنت (chatgpt.com)", "balanced", "firewall", null, 25_000, "h2", sniAt(0), ipVersion = 6),
                    // Irancell: only WireGuard over MASQUE
                    // (Gool) worked in settings. Third stage, so
                    // MCI's working first stage is untouched.
                    Stage("WireGuard روی MASQUE ـ IPv6 + H2", "balanced", "firewall", null, 45_000, "h2", sniAt(0), ipVersion = 6, protocolOverride = "gool"),
                    Stage("WireGuard روی MASQUE ـ H3", "balanced", "firewall", null, 45_000, "h3", sniAt(0), protocolOverride = "gool"),
                    Stage("H3 turbo (chatgpt.com)", "turbo", "firewall", null, 50_000, "h3", sniAt(0)),
                    Stage("H2 + فرگمنت + نویز gfw", "balanced", "gfw", null, 25_000, "h2", sniAt(1)),
                    Stage("H3 balanced + نویز gfw", "balanced", "gfw", null, 25_000, "h3", sniAt(1)),
                    Stage("H2 ironclad + نویز gfw", "ironclad", "gfw", null, 45_000, "h2", sniAt(2)),
                    // Expanded Iran-filtering ranges, LAST so the
                    // fast proven path is untouched (expanding the
                    // early scan broke it in build 132). Seeds are
                    // Aether's own documented MASQUE ranges:
                    // DoH 162.159.36/46, WARP+ 162.159.199,
                    // 162.159.204, WG 188.114.96-99, and IPv6
                    // 2606:4700:103::1 / d0 / d1 gateways.
                    Stage("رنج گسترده IPv4 ـ 162.159.36.1:443 H2", "balanced", "firewall", "162.159.36.1:443", 12_000, "h2", sniAt(0)),
                    Stage("رنج گسترده IPv4 ـ 162.159.46.1:443 H2", "balanced", "firewall", "162.159.46.1:443", 12_000, "h2", sniAt(0)),
                    Stage("رنج گسترده IPv4 ـ 162.159.204.1:443 H2", "balanced", "firewall", "162.159.204.1:443", 12_000, "h2", sniAt(0)),
                    Stage("رنج گسترده IPv4 ـ 162.159.199.2:443 H2", "balanced", "firewall", "162.159.199.2:443", 12_000, "h2", sniAt(0)),
                    Stage("رنج گسترده IPv6 ـ [2606:4700:103::1]:443 H2", "balanced", "firewall", "[2606:4700:103::1]:443", 15_000, "h2", sniAt(0), ipVersion = 6),
                    Stage("رنج گسترده IPv6 ـ [2606:4700:d0::a29f:c602]:443 H2", "balanced", "firewall", "[2606:4700:d0::a29f:c602]:443", 12_000, "h2", sniAt(0), ipVersion = 6),
                    Stage("رنج گسترده IPv6 ـ [2606:4700:d1::a29f:c602]:443 H2", "balanced", "firewall", "[2606:4700:d1::a29f:c602]:443", 12_000, "h2", sniAt(0), ipVersion = 6),
                )
                val operator = detectOperator()
                LogBus.log(LogSource.SYSTEM,
                    "اپراتور شناسایی‌شده: " + when (operator) {
                        "irancell" -> "ایرانسل؛ همه مسیرها بررسی می‌شوند، اول MASQUE با H2"
                        "mci" -> "همراه اول؛ ترتیب قبلی"
                        else -> "نامشخص/وای‌فای؛ ترتیب قبلی"
                    })
                // Irancell: check ALL paths, correctly ordered
                // (Omid 2027-01-01: not only WireGuard-over-
                // MASQUE). MASQUE H2 IPv6/IPv4 first (the path
                // UAC connected on, and the one Psiphon crosses),
                // then Gool H2, H3 turbo, Gool H3, then gfw.
                val masqueStagesOrdered =
                    if (operator == "irancell") listOf(
                        masqueStagesBase[1], masqueStagesBase[0],
                        masqueStagesBase[2], masqueStagesBase[4],
                        masqueStagesBase[3],
                    ) + masqueStagesBase.drop(5)
                    else listOf(
                        // MCI/Wi-Fi: plain MASQUE H3 first, the path
                        // Psiphon/Tor/Xray crossed in the good builds
                        // 106-115. H2-first scan adoption (build 172+)
                        // connected Aether but outputs did not cross.
                        masqueStagesBase[4], masqueStagesBase[0],
                        masqueStagesBase[1], masqueStagesBase[3],
                        masqueStagesBase[2],
                    ) + masqueStagesBase.drop(5)
                // Fast + accurate: the endpoint already saved in
                // the field is tested FIRST as a forced peer
                // (15s). That is the same endpoint the manual
                // button kept finding after auto gave up; testing
                // it first is how connect used to be instant.
                val savedPeer = validPeer(prefs.getString(
                    if (protocol == "wg") "aether_peer_wg"
                    else "aether_peer_masque", "") ?: "")
                val savedStage = savedPeer?.let { peer ->
                    val lastTransport = prefs.getString(
                        "aether_last_transport", "") ?: ""
                    Stage(
                        "اندپوینت ذخیره‌شده $peer",
                        "balanced",
                        if (protocol == "wg") "aggressive" else "firewall",
                        peer, 15_000,
                        transport = if (protocol == "wg") null
                            else lastTransport.takeIf { it == "h2" || it == "h3" }
                                ?: if (operator == "irancell") "h2" else "h3",
                        sniOverride = sniAt(0),
                        ipVersion = if (peer.startsWith("[")) 6 else 4,
                        protocolOverride =
                            if (protocol == "masque" && !quick &&
                                prefs.getString("aether_last_protocol", "") == "gool")
                                "gool" else null,
                    )
                }
                val masqueStages =
                    listOfNotNull(savedStage) + masqueStagesOrdered
                val stagesRaw = if (quick && protocol == "wg") listOf(
                    Stage("اندپوینت ثابت‌شده IPv4 ـ 188.114.99.210:1180", "balanced", "aggressive", "188.114.99.210:1180", 25_000),
                    // Endpoint is hard to find: test IPv6 AND IPv4.
                    Stage("اسکن WireGuard روی IPv6 + نویز aggressive", "balanced", "aggressive", null, 30_000, ipVersion = 6),
                    Stage("اسکن سریع IPv4 + نویز aggressive", "balanced", "aggressive", null, 25_000),
                    Stage("اسکن WireGuard روی IPv6 + نویز balanced", "balanced", "balanced", null, 25_000, ipVersion = 6),
                    Stage("اسکن سریع IPv4 + نویز balanced", "balanced", "balanced", null, 20_000),
                ) else if (protocol == "masque") masqueStages
                else if (protocol == "wg") listOf(
                    Stage("اندپوینت ثابت‌شده IPv4 ـ 188.114.99.210:1180", "balanced", "aggressive", "188.114.99.210:1180", 25_000),
                    Stage("اسکن WireGuard روی IPv6 + نویز aggressive", "balanced", "aggressive", null, 35_000, ipVersion = 6),
                    Stage("اسکن IPv4 balanced + نویز aggressive", "balanced", "aggressive", null, 30_000),
                    Stage("اسکن WireGuard روی IPv6 + نویز balanced", "balanced", "balanced", null, 30_000, ipVersion = 6),
                    Stage("اسکن IPv4 balanced + نویز balanced", "balanced", "balanced", null, 30_000),
                    Stage("پورت 443 روی 162.159.198.1", "balanced", "aggressive", "162.159.198.1:443", 10_000),
                    Stage("پورت 53 روی 188.114.98.1", "balanced", "aggressive", "188.114.98.1:53", 10_000),
                    Stage("پورت 123 روی 188.114.99.1", "balanced", "aggressive", "188.114.99.1:123", 10_000),
                    Stage("پورت 2408 روی 162.159.199.1", "balanced", "aggressive", "162.159.199.1:2408", 10_000),
                    Stage("اسکن thorough IPv6 + نویز aggressive", "thorough", "aggressive", null, 40_000, ipVersion = 6),
                    Stage("اسکن thorough IPv4 + نویز aggressive", "thorough", "aggressive", null, 40_000),
                ) else masqueStages
                val stagesAll = if (protocol == "wg")
                    listOfNotNull(savedStage) +
                        stagesRaw.filter { it.peer != savedPeer }
                    else stagesRaw
                // Outputs cannot cross Gool (build 111 Psiphon
                // regression; Omid 2027-01-01: on Irancell Aether
                // connects but NO output does): never adopt a Gool
                // scan tunnel as first hop for any output engine.
                // Manual Best-endpoint scan stays unfiltered. On
                // auto connect, also skip Aether paths an output
                // already failed to cross.
                val stages = stagesAll.filter { stage ->
                    !(quick && stage.protocolOverride == "gool") &&
                        (!quick || "${stage.protocolOverride ?: protocol}/" +
                            "${stage.transport ?: transport}/${stage.ipVersion}"
                            !in failedAetherPaths)
                }.ifEmpty { failedAetherPaths.clear(); stagesAll }
                var found: String? = null
                var failReason: String? = null
                // Auto must not give up after one pass and force
                // a manual tap (Omid 2027-01-01: manual then
                // finds the same endpoint). The first pass warms
                // Aether's gateway cache, so auto runs a second
                // pass over the main stages itself.
                // Quick connect scan must be fast: one pass over
                // the main stages. Two passes over ~15 stages
                // burned many minutes before the output even
                // started, so nothing looked like it connected.
                // Manual Best-endpoint keeps the full stage list.
                val passes = 1
                for (pass in 1..passes) {
                if (found != null) break
                if (pass > 1) LogBus.log(LogSource.SYSTEM,
                    "اندپوینت خودکار دور اول پیدا نشد؛ دور دوم با کش گرم ادامه دارد، دستی لازم نیست")
                val passStages = if (quick) stages.take(5) else stages
                for ((stageIndex, stage) in passStages.withIndex()) {
                    if (found != null) break
                    val stageBaseline = LogBus.lines.value
                    val stageStart = System.currentTimeMillis()
                    LogBus.log(
                        LogSource.SYSTEM,
                        "Find Best Endpoint مرحله ${stageIndex + 1}/${stages.size}: ${stage.label}",
                    )
                    if (stage.protocolOverride != null &&
                        !identityExists(stage.protocolOverride)) {
                        registerIdentities(stage.protocolOverride)
                    }
                    scanProcess = startAether(
                        stage.protocolOverride ?: protocol, stage.scan, stage.sniOverride ?: sni,
                        stage.transport ?: transport,
                        fragment || stage.transport == "h2",
                        bindPort = SCAN_SOCKS_PORT,
                        useFixedPeer = false,
                        quickReconnect = false,
                        noizeOverride = stage.noize,
                        peerOverride = stage.peer,
                        ipVersion = stage.ipVersion,
                    )
                    var lastProbeAt = 0L
                    while (System.currentTimeMillis() - stageStart < stage.timeoutMs) {
                        val elapsed = (System.currentTimeMillis() - startedAt) / 1000
                        val lastLine = scanLines(stageBaseline)
                            .lastOrNull { it.source == LogSource.AETHER }?.text.orEmpty()
                        _endpointScan.value = _endpointScan.value.copy(
                            message = (if (phase != null) "$phase\n" else "") +
                                "اسکن ${protocolName(protocol)} مرحله " +
                                "${stageIndex + 1}/${stages.size} (${stage.label})… ${elapsed}s" +
                                if (lastLine.isNotBlank()) "\n$lastLine" else "",
                        )
                        if (scanProcess?.isAlive != true) {
                            failReason = "مرحله ${stage.label}: Aether متوقف شد: " +
                                scanLines(stageBaseline)
                                    .lastOrNull { it.source == LogSource.AETHER }?.text
                                    .orEmpty().ifBlank { "بدون پیام" }
                            break
                        }
                        // WG can validate then go stale before an HTTPS
                        // probe succeeds; Aether's validated line is proof.
                        val validated = EndpointParser.validatedEndpoint(
                            scanLines(stageBaseline)
                                .filter { it.source == LogSource.AETHER }
                                .map { it.text },
                            protocol,
                        )
                        if (validated != null) { found = validated
                            lastScanPath = "${stage.protocolOverride ?: protocol}/" +
                                "${stage.transport ?: transport}/${stage.ipVersion}" 
                            prefs.edit().putString("aether_last_protocol",
                                stage.protocolOverride ?: protocol)
                                .putString("aether_last_transport",
                                    stage.transport ?: transport).apply()
                            break }
                        val nowMs = System.currentTimeMillis()
                        val ms = if (nowMs - lastProbeAt >= 700) {
                            lastProbeAt = nowMs
                            SocksProbe.probe(SCAN_SOCKS_PORT, timeoutMs = 500)
                        } else null
                        if (ms != null) {
                            lastScanPath = "${stage.protocolOverride ?: protocol}/" +
                                "${stage.transport ?: transport}/${stage.ipVersion}"
                            found = parseEndpoint(protocol, stageBaseline) ?: stage.peer
                            if (found == null) {
                                failReason = "تونل وصل شد (${ms}ms) ولی اندپوینت از لاگ خوانده نشد"
                            }
                            break
                        }
                        delay(100)
                    }
                    if (!(found != null && keepAliveOnSuccess)) {
                        scanProcess?.stop(); scanProcess = null
                    }
                    if (found == null && stageIndex < stages.lastIndex) {
                        LogBus.log(
                            LogSource.SYSTEM,
                            "مرحله ${stage.label} جواب نداد؛ مرحله بعدی…",
                        )
                        delay(300)
                    }
                }
                }
                if (found == null && failReason == null) {
                    failReason = "هیچ‌کدام از ${stages.size} مرحله (اسکن‌ها + پورت‌های " +
                        "443/53/123/2408) جواب نداد؛ احتمالاً UDP وایرگارد روی این شبکه بسته است"
                }
                if (found != null) {
                    val peerKey = if (protocol == "masque") {
                        "aether_peer_masque"
                    } else {
                        "aether_peer_wg"
                    }
                    prefs.edit()
                        .putString(peerKey, found)
                        .putString("aether_best_endpoint", found)
                        .putString("aether_best_protocol", protocol)
                        .apply()
                    _endpointScan.value = EndpointScanState(
                        running = phase != null, protocol = protocol, endpoint = found,
                        message = (if (phase != null) "$phase تمام شد ✓\n" else "") +
                            "بهترین اندپوینت ${protocolName(protocol)} پیدا و در فیلد خودش ذخیره شد: $found",
                    )
                    LogBus.log(LogSource.SYSTEM, "Find Best Endpoint: $found ذخیره شد")
                    keepScanAlive = keepAliveOnSuccess
                    return true
                } else {
                    val reason = failReason ?: "اندپوینت سالمی پیدا نشد"
                    _endpointScan.value = EndpointScanState(
                        running = phase != null, protocol = protocol,
                        message = (if (phase != null) "$phase تمام شد\n" else "") +
                            "اندپوینت ${protocolName(protocol)} پیدا نشد: $reason",
                    )
                    LogBus.log(LogSource.SYSTEM, "Find Best Endpoint ناموفق: $reason")
                    return false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _endpointScan.value = EndpointScanState(
                    running = phase != null, protocol = protocol,
                    message = (if (phase != null) "$phase تمام شد\n" else "") +
                        "خطای ${protocolName(protocol)}: ${e.message ?: e.javaClass.simpleName}",
                )
                return false
            } finally {
                if (!keepScanAlive) {
                    scanProcess?.stop(); scanProcess = null
                }
            }
        }
    }

    /** Lines added since [baseline] (LogBus caps at 600, so an index
     *  mark would drift; diff against the baseline snapshot). */
    private fun scanLines(baseline: List<ir.onlywolf.vpn.core.LogLine>) =
        LogBus.lines.value.filter { it !in baseline }

    /** Endpoint Aether actually used: validated/chosen edge from its
     *  log lines since the scan started, else the *-lastconn cache. */
    private fun parseEndpoint(
        protocol: String,
        baseline: List<ir.onlywolf.vpn.core.LogLine>,
    ): String? {
        val texts = scanLines(baseline)
            .filter { it.source == LogSource.AETHER }.map { it.text }
        EndpointParser.validatedEndpoint(texts, protocol)?.let { return it }
        EndpointParser.chosenEndpoint(texts)?.let { return it }
        return runCatching {
            File(filesDir, "aether").listFiles()
                ?.filter { it.name.contains("lastconn") }
                ?.sortedByDescending { it.lastModified() }
                ?.firstNotNullOfOrNull { f ->
                    Regex("(\\d{1,3}(\\.\\d{1,3}){3}:\\d{1,5})")
                        .find(f.readText())?.value
                        ?.let { EndpointParser.validPeer(it) }
                }
        }.getOrNull()
    }

    private fun validPeer(raw: String): String? = EndpointParser.validPeer(raw)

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
            .putString(peerKey, best)
            .apply()
        LogBus.log(LogSource.SYSTEM, "بهترین اندپوینت پیدا و خودکار در فیلد گذاشته شد: $best (${protocolName(protocol)})")
        _endpointScan.value = EndpointScanState(
            running = false,
            protocol = if (peerKey == "aether_peer_wg") "wg" else "masque",
            endpoint = best,
            message = "✅ اندپوینت خودکار پیدا و در فیلد گذاشته شد: $best",
        )
    }

    private fun startXray(outboundJson: String, firstHopOutboundJson: String? = null) {
        val dir = File(filesDir, "xray").apply { mkdirs() }
        val configFile = File(dir, "config.json")
        configFile.writeText(XrayConfig.build(outboundJson, firstHopOutboundJson, aetherPort))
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

    private fun startXrayFreedom(firstHopOutboundJson: String) {
        val dir = File(filesDir, "xray").apply { mkdirs() }
        val configFile = File(dir, "config.json")
        configFile.writeText(XrayConfig.buildFreedom(firstHopOutboundJson))
        val bin = File(applicationInfo.nativeLibraryDir, "libxray.so")
        xray = CoreProcess(
            source = LogSource.XRAY,
            command = listOf(bin.absolutePath, "run", "-c", configFile.absolutePath),
            workDir = dir,
            env = mapOf("HOME" to dir.absolutePath,
                "TMPDIR" to cacheDir.absolutePath,
                "XRAY_LOCATION_ASSET" to dir.absolutePath),
        ).also { it.start(scope) }
    }


    /**
     * Split tunnel for EVERY output engine (Xray/Psiphon/Tor/
     * WireGuard via startTun): only selected
     * apps enter the TUN, the rest use direct internet. Our own
     * package is never allowed in (loop prevention for cores).
     */
    private fun applySplitTunnel(builder: VpnService.Builder) {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val split = prefs.getBoolean("split_tunnel", false)
        val splitApps = prefs.getStringSet("split_apps", emptySet())
            ?.filter { it != packageName } ?: emptyList()
        if (split && splitApps.isNotEmpty()) {
            var added = 0
            splitApps.forEach { pkg ->
                runCatching { builder.addAllowedApplication(pkg); added++ }
                    .onFailure {
                        LogBus.log(LogSource.TUN,
                            "split tunnel ($engine): $pkg اضافه نشد: ${it.message}")
                    }
            }
            LogBus.log(LogSource.TUN,
                "split tunnel ($engine): $added برنامه از VPN، بقیه مستقیم")
            if (added == 0) runCatching {
                builder.addDisallowedApplication(packageName)
            }
        } else {
            if (split) LogBus.log(LogSource.TUN,
                "split tunnel ($engine) روشن است ولی برنامه‌ای انتخاب نشده؛ همه از VPN")
            runCatching { builder.addDisallowedApplication(packageName) }
        }
    }

    private fun startTun(socksPort: Int = XrayConfig.SOCKS_INBOUND_PORT): Boolean {
        return try {
            startTunInternal(socksPort)
        } catch (e: Throwable) {
            // Native load/JNI failures (UnsatisfiedLinkError etc.) must
            // surface as a TUN error in log/UI, never crash the app.
            LogBus.log(
                LogSource.TUN,
                "TUN failed: ${e.javaClass.name}: ${e.message}",
            )
            runCatching { tunFd?.close() }
            tunFd = null
            tproxy = null
            false
        }
    }


    /** Automatic best MTU per protocol stack (no manual setting):
     *  1500 minus encapsulation overhead of first hop + output.
     *  UDP-in-UDP stacks (WG/Hysteria2/Psiphon/Tor over MASQUE)
     *  get 1280 to avoid fragmentation stalls; plain TCP Xray
     *  over MASQUE H3 keeps 1400; Gool double-WG gets 1240. */
    private fun autoMtu(): Int {
        val mtu = when {
            firstHopProxy != null && engine == "xray" -> 1280
            engine == "psiphon" -> 1280
            // TUN packet + WG overhead (60) + SOCKS UDP header must
            // fit the MASQUE datagram; at 1200 full-size packets
            // silently dropped and the WG output sat on TUN with
            // no traffic (Omid, MCI, 2027-01-01).
            engine == "wireguard" -> 1100
            lastProtocol == "gool" || lastProtocol == "gool-classic" -> 1240
            lastProtocol == "wg" -> 1280
            else -> 1400
        }
        LogBus.log(LogSource.TUN,
            "MTU خودکار: $mtu (خروجی=$engine ورودی=${if (firstHopProxy != null) "proxy" else lastProtocol})")
        return mtu
    }

    private fun startTunInternal(socksPort: Int): Boolean {
        // 1400 for every engine: the old 8500 jumbo MTU fragmented
        // badly through TCP tunnels (Psiphon/Tor) and made Telegram
        // connect/drop repeatedly.
        // Psiphon nests SSH inside MASQUE: 1280 avoids fragmentation
        // stalls on that double encapsulation; others keep 1400.
        // A stale hev/TUN from the previous attempt (WireGuard
        // recovery) made the UI sit on TUN forever: stop it first
        // AND wait until the native thread has really exited.
        // TProxyStopService is asynchronous; starting a new hev
        // while the old one still owns the TUN fd made the new
        // start fail/hang on the TUN stage every retry.
        val oldTp = tproxy
        if (oldTp != null) {
            runCatching { oldTp.TProxyStopService() }
            val stopDeadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < stopDeadline &&
                runCatching { oldTp.TProxyIsRunning() }.getOrDefault(false)
            ) {
                Thread.sleep(100)
            }
            tproxy = null
        }
        runCatching { tunFd?.close() }; tunFd = null
        val mtu = autoMtu()
        LogBus.log(LogSource.TUN, "starting TUN mtu=$mtu sdk=${Build.VERSION.SDK_INT}")
        val builder = Builder()
            .setSession("OnlyWolfVpn")
            .setMtu(mtu)
            .addAddress(TUN_IPV4, 30)
            .addRoute("0.0.0.0", 0)
            // Route IPv6 into the TUN too so it cannot leak around the VPN
            // (tunnel path itself is IPv4; see docs/ARCHITECTURE.md).
            .addAddress(TUN_IPV6, 128)
            .addRoute("::", 0)
            .addDnsServer(MAPDNS_IPV4)
            .setBlocking(false)
        applySplitTunnel(builder)

        val fd = builder.establish() ?: return false
        tunFd = fd

        val hevConfig = File(filesDir, "hev.yml")
        hevConfig.writeText(
            """
            tunnel:
              name: tun0
              mtu: $mtu
              ipv4: $TUN_IPV4
              ipv6: '$TUN_IPV6'
              icmp: 'off'
            socks5:
              port: $socksPort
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
              connect-timeout: 15000
              tcp-read-write-timeout: 1800000
              udp-read-write-timeout: 300000
            """.trimIndent()
        )
        val tp = TProxyService()
        tproxy = tp
        // Bounded: a blocking native start must not freeze the
        // connect loop on the TUN stage forever.
        val okBox = java.util.concurrent.atomic.AtomicBoolean(false)
        val starter = Thread {
            okBox.set(runCatching {
                tp.TProxyStartService(hevConfig.absolutePath, fd.fd)
            }.getOrDefault(false))
        }.apply { isDaemon = true; start() }
        starter.join(10_000)
        val ok = if (starter.isAlive) {
            LogBus.log(LogSource.TUN, "hev start timeout (10s)؛ TUN دوباره ساخته می‌شود")
            // Unblock the stuck native start so it cannot later
            // grab the fd we are about to close/reuse.
            runCatching { tp.TProxyStopService() }
            starter.join(2_000)
            false
        } else okBox.get()
        LogBus.log(LogSource.TUN, "hev TProxyStartService -> $ok")
        if (!ok) {
            runCatching { fd.close() }
            if (tunFd === fd) tunFd = null
            tproxy = null
        }
        return ok
    }

    // ---------------- kill switch supervisor ----------------

    private fun startSupervisor() {
        supervisorJob?.cancel()
        supervisorJob = scope.launch {
            var probeFailures = 0
            var recoveries = 0
            var psiphonDownChecks = 0
            var tick = 0
            var lastUidBytes = 0L
            while (isActive && _state.value.isUp &&
                _state.value !is ConnectionState.KillSwitch
            ) {
                delay(5_000); tick++
                // Screen off/locked: keep WakeLock+WifiLock held
                // until manual disconnect, re-acquiring if the
                // system dropped them.
                acquireLocks()
                if (_state.value !is ConnectionState.Connected) continue
                val firstHopAlive = if (firstHopProxy != null)
                    (proxyBridge == null || proxyBridge?.isRunning == true)
                    else aether?.isAlive == true
                val engineAlive = when (engine) {
                    "wireguard" -> xray?.isAlive == true && wgRelay?.isRunning == true
                    "xray", "proxy" -> xray?.isAlive == true
                    "tor" -> tor?.isAlive == true
                    "psiphon" -> psiphonConnected
                    else -> aether?.isAlive == true
                }
                var reason: String? = null
                // Psiphon briefly reports not-connected while it
                // re-establishes internally; give it grace checks
                // instead of tearing the whole tunnel down.
                if (engine == "psiphon" && firstHopAlive && !engineAlive) {
                    psiphonDownChecks++
                    if (psiphonDownChecks == 1 || psiphonDownChecks % 6 == 0)
                        LogBus.log(LogSource.PSIPHON,
                            "سایفون موقتاً قطع گزارش شد ($psiphonDownChecks/12)؛ منتظر اتصال مجدد داخلی خودش (همان کشور)…")
                    if (psiphonDownChecks < 12) continue
                } else if (engineAlive) {
                    psiphonDownChecks = 0
                }
                if (!firstHopAlive || !engineAlive) {
                    reason = "هسته ${if (!firstHopAlive) "Aether" else engine.uppercase()} قطع شد"
                } else if (tick % 3 != 0) {
                    // Probe every 15s for all engines: 5s probing on
                    // lossy Irancell/WiFi caused false failures and
                    // full-teardown loops (whole internet flapping).
                    continue
                } else {
                    // If real app traffic is flowing, the tunnel is
                    // alive even if probe destinations are blocked.
                    val uidBytes = TrafficStats.getUidRxBytes(Process.myUid()) +
                        TrafficStats.getUidTxBytes(Process.myUid())
                    val flowing = lastUidBytes > 0 &&
                        uidBytes - lastUidBytes > 5_000
                    lastUidBytes = uidBytes
                    val ms = if (flowing) 1L else
                        SocksProbe.probe(finalSocksPort, timeoutMs = 8_000)
                    if (ms == null) {
                        probeFailures++
                        LogBus.log(
                            LogSource.SYSTEM,
                            "پروب سلامت تونل ناموفق ($probeFailures)؛ " +
                                "منتظر اتصال مجدد داخلی Aether…",
                        )
                        // 4x15s=1min of real silence (probe failed AND
                        // no app traffic flowing) before reconnect:
                        // 3 minutes left a dead server showing
                        // connected while apps hung (Omid
                        // 2027-01-01: stability/disconnect-reconnect).
                        val threshold = 4
                        if (probeFailures >= threshold) {
                            reason = "ترافیک تونل قطع شد ($threshold پروب ناموفق)"
                        }
                    } else {
                        probeFailures = 0
                        recoveries = 0
                    }
                }
                if (reason != null) {
                    probeFailures = 0
                    recoveries++
                    // Psiphon flap: first restart only Psiphon,
                    // keeping Aether, TUN and hev up on the same
                    // SOCKS port so apps see a short pause, not a
                    // full tunnel teardown.
                    var recovered = if (!firstHopAlive && engineAlive) {
                        // Only the first hop died: restart just it on
                        // the same local SOCKS port, keeping the
                        // output engine, TUN and apps connected.
                        recoverFirstHopOnly(reason)
                    } else if (engine == "psiphon" && recoveries <= 3) {
                        // Same Germany, fresh servers, Aether+TUN held.
                        recoverPsiphonOnly(reason)
                    } else {
                        recoverTunnel(reason)
                    }
                    // Omid: connected until HE disconnects manually.
                    // NEVER kill-switch/give up: TUN stays held (no
                    // leak) and recovery cycles indefinitely with
                    // backoff (Psiphon: same Germany, psiphon-only
                    // mostly, full Aether+Psiphon every 3rd cycle).
                    // Manual disconnect cancels this supervisor job.
                    var cycle = 0
                    while (!recovered && isActive && _state.value.isUp) {
                        cycle++
                        LogBus.log(LogSource.SYSTEM,
                            "بازیابی هنوز موفق نشده (چرخه $cycle)؛ TUN نگه داشته شد، ۱۵ ثانیه بعد دوباره خودکار… تا قطع دستی ادامه دارد")
                        delay(15_000)
                        recovered = if (engine == "psiphon" && cycle % 3 != 0)
                            recoverPsiphonOnly(reason)
                        else recoverTunnel(reason)
                    }
                    if (!recovered) break
                    recoveries = 0; psiphonDownChecks = 0
                    LogBus.log(LogSource.SYSTEM, "بازیابی خودکار موفق شد؛ اتصال ادامه دارد")
                }
            }
        }
    }

    /**
     * Restart Aether (fresh thorough rescan, new endpoint) + Xray while
     * the TUN/hev stay up: packets keep entering the TUN and are dropped
     * until the tunnel is back — never a direct-internet leak.
     */
    /** Restart only Psiphon (same region first, same SOCKS port);
     *  Aether first hop, TUN and hev stay up. */
    private suspend fun recoverFirstHopOnly(reason: String): Boolean {
        LogBus.log(LogSource.SYSTEM,
            "بازیابی فقط هاپ اول بدون قطع خروجی/TUN: $reason")
        setState(ConnectionState.Recovering(reason))
        val ok = if (firstHopProxy != null) {
            if (proxyBridge == null) {
                // Native HTTP/SOCKS5 hop: no bridge to restart;
                // the engine re-dials through the proxy itself.
                true
            } else {
                proxyBridge?.stop(); proxyBridge = null
                val bridge = ProxyBridge(firstHopProxy!!) {
                    LogBus.log(LogSource.PROXY, it)
                }
                if (bridge.start()) { proxyBridge = bridge; true } else false
            }
        } else {
            aether?.stop(); aether = null
            delay(1_000)
            startAetherStage(getSharedPreferences("settings", MODE_PRIVATE))
        }
        if (ok) {
            // Give the output engine a moment to re-dial through
            // the restored first hop on the same SOCKS port.
            delay(3_000)
            setState(ConnectionState.Connected)
            startNotificationUpdater()
            LogBus.log(LogSource.SYSTEM,
                "هاپ اول برگشت؛ خروجی و TUN قطع نشدند")
        }
        return ok
    }

    private suspend fun recoverPsiphonOnly(reason: String): Boolean {
        LogBus.log(LogSource.PSIPHON,
            "بازیابی سایفون بدون قطع TUN: $reason — فقط سایفون دوباره وصل می‌شود…")
        setState(ConnectionState.Recovering(reason))
        runCatching { psiphon?.stop() }; psiphon = null
        psiphonConnected = false
        delay(1_500)
        if (!startPsiphon(lastUpstreamUrl)) {
            LogBus.log(LogSource.PSIPHON, "بازیابی فقط‌سایفون موفق نشد؛ بازیابی کامل…")
            return false
        }
        setState(ConnectionState.Connected)
        startNotificationUpdater()
        return true
    }

    private suspend fun recoverTunnel(reason: String): Boolean {
        // Supervisor and the network-return watcher can both ask
        // for recovery (flight mode); running two recoveries at
        // once tore down each other's cores and crashed/stuck
        // the chain. One at a time.
        if (!recoveryInProgress.compareAndSet(false, true)) {
            LogBus.log(LogSource.SYSTEM,
                "بازیابی دیگری در جریان است؛ درخواست تکراری رد شد")
            return false
        }
        try {
        LogBus.log(LogSource.SYSTEM,
            "بازیابی خودکار: $reason — TUN نگه داشته شد (بدون نشت مستقیم)، " +
                "هاپ اول و موتور ${engine.uppercase()} دوباره وصل می‌شوند…")
        setState(ConnectionState.Recovering(reason))
        stopEngines()
        delay(1_000)
        // Aether recovery uses a fresh thorough rescan: clear pinned
        // endpoints so a dead cached gateway cannot win again.
        if (firstHopProxy == null) {
            getSharedPreferences("settings", MODE_PRIVATE).edit()
                .putBoolean("aether_find_best", true).apply()
        }
        if (!runStages(lastOutboundJson ?: "", tunHeld = true)) {
            LogBus.log(LogSource.SYSTEM, "بازیابی موفق نشد")
            return false
        }
        setState(ConnectionState.Connected)
        startNotificationUpdater()
        return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A recovery crash must not kill the app/chain.
            LogBus.log(LogSource.SYSTEM,
                "بازیابی خطا داد ولی برنامه ادامه می‌دهد: ${e.message}")
            return false
        } finally {
            recoveryInProgress.set(false)
        }
    }

    private fun stopEngines() {
        xray?.stop(); xray = null
        wgRelay?.stop(); wgRelay = null
        tor?.stop(); tor = null
        runCatching { psiphon?.stop() }; psiphon = null
        psiphonConnected = false
        proxyBridge?.stop(); proxyBridge = null
        aether?.stop(); aether = null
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
        sessionEndpoint = null; sessionEndpointProtocol = null
        failedAetherPaths.clear(); currentAetherPath = null
        if (userInitiated) getSharedPreferences("settings", MODE_PRIVATE).edit()
            .putBoolean("want_connected", false).apply()
        unregisterNetworkWatch()
        releaseLocks()
        connectJob?.cancel()
        supervisorJob?.cancel()
        teardownAll()
        _lanes.value = emptyList()
        setState(ConnectionState.Idle)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Reverse-order teardown: hev -> TUN -> Xray -> Aether. */
    private fun teardownAll() {
        scanJob?.cancel(); scanJob = null
        scanProcess?.stop(); scanProcess = null
        notifJob?.cancel(); notifJob = null
        connectedAtMs = 0L
        _connectedAtMs.value = 0L
        runCatching { tproxy?.TProxyStopService() }
        tproxy = null
        runCatching { tunFd?.close() }
        tunFd = null
        stopEngines()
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
        val connected = _state.value is ConnectionState.Connected || _state.value is ConnectionState.Recovering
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
        val bigText = listOf(trafficText, text, timerText).filter { it.isNotBlank() }
            .joinToString("\n")
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("OnlyWolfVPN 🐺")
            .setContentText(listOf(trafficText, timerText).filter { it.isNotBlank() }.joinToString("  •  ").ifBlank { text })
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
            while (isActive && (_state.value is ConnectionState.Connected || _state.value is ConnectionState.Recovering)) {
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
        const val ACTION_FIND_BEST = "ir.onlywolf.vpn.FIND_BEST"
        const val ACTION_CANCEL_FIND_BEST = "ir.onlywolf.vpn.CANCEL_FIND_BEST"
        const val EXTRA_OUTBOUND_JSON = "outbound_json"
        const val EXTRA_PROTOCOL = "protocol"

        private const val CHANNEL_ID = "onlywolfvpn"
        private const val NOTIF_ID = 1
        private const val TUN_IPV4 = "198.18.0.1"
        private const val TUN_IPV6 = "fc00::1"
        private const val MAPDNS_IPV4 = "198.18.0.2"
        private const val AETHER_TIMEOUT_MS = 180_000L
        private const val AETHER_FALLBACK_TIMEOUT_MS = 90_000L
        private const val AETHER_GOOL_TIMEOUT_MS = 150_000L
        private const val DEFAULT_SNI = "chatgpt.com"
        private const val XRAY_TIMEOUT_MS = 60_000L
        private const val SCAN_SOCKS_PORT = 1821
        private const val SCAN_TIMEOUT_MS = 90_000L
        private const val TOR_SOCKS_PORT = 9050
        private const val TOR_ATTEMPT_MS = 120_000L
        private const val PSIPHON_SOCKS_PORT = 10809
        private const val PSIPHON_TIMEOUT_MS = 300_000L

        @Volatile
        private var _finalSocksPort: Int = XrayConfig.SOCKS_INBOUND_PORT

        private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
        val state: StateFlow<ConnectionState> = _state.asStateFlow()
        private val _connectedAtMs = MutableStateFlow(0L)
        val connectedAtMsFlow: StateFlow<Long> = _connectedAtMs.asStateFlow()

        private val _lanes = MutableStateFlow<List<ConnectLane>>(emptyList())
        val lanes: StateFlow<List<ConnectLane>> = _lanes.asStateFlow()

        private val _endpointScan = MutableStateFlow(EndpointScanState())
        val endpointScan: StateFlow<EndpointScanState> = _endpointScan.asStateFlow()

        /** Real in-tunnel ping through the active engine's SOCKS port. */
        suspend fun pingThroughTunnel(): Long? =
            SocksProbe.probe(_finalSocksPort, timeoutMs = 10_000)
    }
}
