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
import ir.onlywolf.vpn.core.EndpointParser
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
    private var scanJob: Job? = null
    private var scanProcess: CoreProcess? = null

    private var aether: CoreProcess? = null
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
        teardownAll()
        scope.cancel()
        super.onDestroy()
    }

    // ---------------- connection sequence ----------------

    private fun connect(outboundJson: String) {
        lastOutboundJson = outboundJson
        if (connectJob?.isActive == true || _state.value.isUp) return
        connectJob = scope.launch {
            try {
                // Stage 1: Aether first, real-traffic gate. Protocol and
                // scan mode come from Settings; with auto-fallback on, a
                // protocol that fails the gate (e.g. MASQUE blocked on
                // Irancell) automatically falls through to the next one.
                setState(ConnectionState.StartingAether)
                val prefs = getSharedPreferences("settings", MODE_PRIVATE)
                // Auto is the default (like the first versions): one-time
                // migration so existing installs also land on Auto.
                if (!prefs.getBoolean("aether_auto_default_v1", false)) {
                    prefs.edit().putString("aether_protocol", "auto")
                        .putBoolean("aether_auto_default_v1", true).apply()
                }
                val chosen = prefs.getString("aether_protocol", "auto") ?: "auto"
                val scan = prefs.getString("aether_scan", "balanced") ?: "balanced"
                val fallback = prefs.getBoolean("aether_fallback", true)
                val sni = validSni(prefs.getString("aether_sni", "") ?: "")
                val transport = prefs.getString("aether_transport", "h3")?.takeIf { it in listOf("h2","h3","none") } ?: "h3"
                val fragment = prefs.getBoolean("aether_fragment", true)
                // (protocol, rescan) attempts. A WG-family tunnel can
                // validate then go stale on the same endpoint; retrying
                // the cached endpoint loops forever, so the second
                // attempt forces a fresh thorough rescan for a
                // different endpoint/port.
                val protocols: List<Pair<String, Boolean>> = if (chosen == "auto") {
                    // Auto: MASQUE H3 first (works on MCI+Irancell),
                    // then Gool (outer MASQUE H3), then WG, Classic last.
                    listOf("masque", "gool", "wg", "gool-classic").map { it to false }
                } else buildList {
                    add(chosen to false)
                    if (chosen != "masque") add(chosen to true)
                    if (fallback) {
                        listOf("masque", "gool", "wg", "gool-classic")
                            .filter { it != chosen }
                            .forEach { add(it to false) }
                    }
                }
                if (chosen == "auto") {
                    LogBus.log(LogSource.SYSTEM,
                        "حالت خودکار (Auto): اول MASQUE H3، بعد Gool، WireGuard و Gool Classic")
                }
                var aetherOk = false
                for ((index, attempt) in protocols.withIndex()) {
                    val (protocol, rescan) = attempt
                    LogBus.log(
                        LogSource.SYSTEM,
                        "تلاش Aether با پروتکل ${protocolName(protocol)} و اسکن $scan و SNI=$sni و ترنسپورت ${if (transport=="none") "Nothing (پیش‌فرض Aether)" else transport.uppercase()}" + if (transport == "h2" && fragment) " + Fragment" else "" +
                            if (protocols.size > 1) " (${index + 1}/${protocols.size})" else "",
                    )
                    // Pre-register missing identities directly (with
                    // fragment) so Gool does not have to register its
                    // WG identity through the MASQUE tunnel, where it
                    // hangs; same for plain WG/Classic first run.
                    if (protocol != "masque" && !identityExists(protocol)) {
                        registerIdentities(protocol)
                    }
                    val logBaseline = LogBus.lines.value
                    aether = startAether(
                        protocol,
                        if (rescan) "thorough" else scan,
                        sni, transport, fragment,
                        // Rescan must ignore any pinned endpoint too:
                        // a saved dead WG peer otherwise wins forever.
                        useFixedPeer = !rescan,
                        quickReconnect = if (rescan) false else null,
                    )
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
                            scanLines(logBaseline).count {
                                it.source == LogSource.AETHER &&
                                    "registration retry" in it.text
                            } >= 3
                    }
                    if (awaitTraffic(
                            XrayConfig.AETHER_SOCKS_PORT, timeout,
                            earlyAbort = goolRegistrationFailed,
                        ) { aether?.isAlive == true }
                    ) {
                        // Stability window: WG validated then went stale
                        // ~11s later. Hold 12s and probe again before
                        // handing the tunnel to Xray; a tunnel that
                        // dies here retries with a fresh rescan instead
                        // of looping on the dead endpoint.
                        LogBus.log(
                            LogSource.SYSTEM,
                            "Aether/${protocolName(protocol)} تأیید شد؛ چک پایداری ۱۲ ثانیه‌ای…",
                        )
                        delay(12_000)
                        val stableMs = if (aether?.isAlive == true) {
                            SocksProbe.probe(XrayConfig.AETHER_SOCKS_PORT, timeoutMs = 8_000)
                        } else {
                            null
                        }
                        if (stableMs != null) {
                            LogBus.log(
                                LogSource.SYSTEM,
                                "Aether با پروتکل ${protocolName(protocol)} وصل و پایدار شد (${stableMs}ms)",
                            )
                            saveBestEndpoint(protocol)
                            lastProtocol = protocol
                            aetherOk = true
                            break
                        }
                        LogBus.log(
                            LogSource.SYSTEM,
                            "تونل ${protocolName(protocol)} بعد از تأیید قطع/stale شد؛ تلاش بعدی با اسکن تازه",
                        )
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
            } catch (e: Throwable) {
                // UnsatisfiedLinkError (native lib load failure on old
                // 32-bit devices) is an Error, not an Exception; catching
                // only Exception let it crash the whole app at TUN stage.
                LogBus.log(LogSource.SYSTEM, "connect failed: ${e.javaClass.name}: ${e.message}")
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
    ): CoreProcess {
        val dir = File(filesDir, "aether").apply { mkdirs() }
        val bin = File(applicationInfo.nativeLibraryDir, "libaether.so")
        // MASQUE H3 is what actually connects for Omid (MCI+Irancell);
        // Gool's outer hop is forced to H3 so an H2/Nothing setting
        // cannot break it. Plain MASQUE keeps the user's choice.
        val effTransport = if (protocol == "gool") "h3" else transport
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
        val noize = noizeOverride ?: if (protocol == "masque" || protocol == "gool") "firewall" else "balanced"
        val command = mutableListOf(
            bin.absolutePath,
            protocolFlag, "--scan", scanFlag, "-4",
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
            command += listOf("--masque-sni", sni)
            if (effTransport == "h2") command += "--h2"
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
            "AETHER_IP" to "4",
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
            env["AETHER_MASQUE_SNI"] = sni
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
        // Endpoint fields are per family: Gool scans its MASQUE hop,
        // Gool Classic its WireGuard outer hop.
        val protocol = when (requested) {
            "wg", "gool-classic" -> "wg"
            else -> "masque"
        }
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val scan = if (protocol == "wg") "thorough" else "ironclad"
        val sni = validSni(prefs.getString("aether_sni", "") ?: "")
        val transport = prefs.getString("aether_transport", "h3")
            ?.takeIf { it in listOf("h2", "h3", "none") } ?: "h3"
        val fragment = prefs.getBoolean("aether_fragment", true)
        _endpointScan.value = EndpointScanState(
            running = true, protocol = protocol,
            message = "در حال اسکن ${protocolName(protocol)} برای بهترین اندپوینت… ($scan، ممکن است چند دقیقه طول بکشد)",
        )
        LogBus.log(LogSource.SYSTEM, "Find Best Endpoint: شروع اسکن ${protocolName(protocol)}")
        scanJob = scope.launch {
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
                )
                val stages = if (protocol == "wg") listOf(
                    Stage("اسکن balanced + نویز balanced", "balanced", "balanced", null, 120_000),
                    Stage("اسکن thorough + نویز balanced", "thorough", "balanced", null, 180_000),
                    Stage("پورت 443 روی 162.159.192.1", "balanced", "balanced", "162.159.192.1:443", 45_000),
                    Stage("پورت 53 روی 188.114.96.1", "balanced", "balanced", "188.114.96.1:53", 45_000),
                    Stage("پورت 123 روی 188.114.97.1", "balanced", "balanced", "188.114.97.1:123", 45_000),
                    Stage("پورت 2408 روی 162.159.195.1", "balanced", "aggressive", "162.159.195.1:2408", 45_000),
                    Stage("اسکن ironclad + نویز aggressive", "ironclad", "aggressive", null, 240_000),
                    Stage("اسکن stealth + نویز light", "stealth", "light", null, 240_000),
                ) else listOf(
                    Stage("اسکن ironclad", "ironclad", null, null, SCAN_TIMEOUT_MS),
                )
                var found: String? = null
                var failReason: String? = null
                for ((stageIndex, stage) in stages.withIndex()) {
                    if (found != null) break
                    val stageBaseline = LogBus.lines.value
                    val stageStart = System.currentTimeMillis()
                    LogBus.log(
                        LogSource.SYSTEM,
                        "Find Best Endpoint مرحله ${stageIndex + 1}/${stages.size}: ${stage.label}",
                    )
                    scanProcess = startAether(
                        protocol, stage.scan, sni, transport, fragment,
                        bindPort = SCAN_SOCKS_PORT,
                        useFixedPeer = false,
                        quickReconnect = false,
                        noizeOverride = stage.noize,
                        peerOverride = stage.peer,
                    )
                    while (System.currentTimeMillis() - stageStart < stage.timeoutMs) {
                        val elapsed = (System.currentTimeMillis() - startedAt) / 1000
                        val lastLine = scanLines(stageBaseline)
                            .lastOrNull { it.source == LogSource.AETHER }?.text.orEmpty()
                        _endpointScan.value = _endpointScan.value.copy(
                            message = "اسکن ${protocolName(protocol)} مرحله " +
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
                        if (validated != null) { found = validated; break }
                        val ms = SocksProbe.probe(SCAN_SOCKS_PORT, timeoutMs = 6_000)
                        if (ms != null) {
                            found = parseEndpoint(protocol, stageBaseline) ?: stage.peer
                            if (found == null) {
                                failReason = "تونل وصل شد (${ms}ms) ولی اندپوینت از لاگ خوانده نشد"
                            }
                            break
                        }
                        delay(2_000)
                    }
                    scanProcess?.stop(); scanProcess = null
                    if (found == null && stageIndex < stages.lastIndex) {
                        LogBus.log(
                            LogSource.SYSTEM,
                            "مرحله ${stage.label} جواب نداد؛ مرحله بعدی…",
                        )
                        delay(1_000)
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
                        running = false, protocol = protocol, endpoint = found,
                        message = "بهترین اندپوینت ${protocolName(protocol)} پیدا و در فیلد ذخیره شد: $found",
                    )
                    LogBus.log(LogSource.SYSTEM, "Find Best Endpoint: $found ذخیره شد")
                } else {
                    val reason = failReason ?: "اندپوینت سالمی پیدا نشد"
                    _endpointScan.value = EndpointScanState(
                        running = false, protocol = protocol,
                        message = "پیدا نشد: $reason",
                    )
                    LogBus.log(LogSource.SYSTEM, "Find Best Endpoint ناموفق: $reason")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _endpointScan.value = EndpointScanState(
                    running = false, protocol = protocol,
                    message = "خطا: ${e.message ?: e.javaClass.simpleName}",
                )
            } finally {
                scanProcess?.stop(); scanProcess = null
                if (!_state.value.isUp && !_state.value.isBusy) {
                    stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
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
        return try {
            startTunInternal()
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

    private fun startTunInternal(): Boolean {
        // Jumbo MTU can make establish() fail on old devices; use a
        // conservative MTU before Android 10.
        val mtu = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) 1500 else 8500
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
              mtu: $mtu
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
            var recoveries = 0
            while (isActive && _state.value.isUp &&
                _state.value !is ConnectionState.KillSwitch
            ) {
                delay(5_000)
                if (_state.value !is ConnectionState.Connected) continue
                val aetherAlive = aether?.isAlive == true
                val xrayAlive = xray?.isAlive == true
                var reason: String? = null
                if (!aetherAlive || !xrayAlive) {
                    reason = "هسته ${if (!aetherAlive) "Aether" else "Xray"} قطع شد"
                } else {
                    // Aether reconnects internally (WG stale/reconnect);
                    // a few failed probes are transient, not kill switch.
                    val ms = SocksProbe.probe(
                        XrayConfig.SOCKS_INBOUND_PORT, timeoutMs = 8_000,
                    )
                    if (ms == null) {
                        probeFailures++
                        LogBus.log(
                            LogSource.SYSTEM,
                            "پروب سلامت تونل ناموفق ($probeFailures/6)؛ " +
                                "منتظر اتصال مجدد داخلی Aether…",
                        )
                        if (probeFailures >= 6) {
                            reason = "ترافیک تونل قطع شد (۶ پروب ناموفق)"
                        }
                    } else {
                        probeFailures = 0
                        recoveries = 0
                    }
                }
                if (reason != null) {
                    probeFailures = 0
                    recoveries++
                    if (recoveries > 3 || !recoverTunnel(reason)) {
                        enterKillSwitch(
                            "$reason؛ بازیابی خودکار بعد از $recoveries تلاش موفق نشد",
                        )
                        break
                    }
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
    private suspend fun recoverTunnel(reason: String): Boolean {
        val outbound = lastOutboundJson ?: return false
        LogBus.log(
            LogSource.SYSTEM,
            "بازیابی خودکار: $reason — TUN نگه داشته شد (بدون نشت مستقیم)، " +
                "Aether با اسکن تازه دوباره وصل می‌شود…",
        )
        setState(ConnectionState.Recovering(reason))
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val sni = validSni(prefs.getString("aether_sni", "") ?: "")
        val transport = prefs.getString("aether_transport", "h3")
            ?.takeIf { it in listOf("h2", "h3", "none") } ?: "h3"
        val fragment = prefs.getBoolean("aether_fragment", true)
        xray?.stop(); xray = null
        aether?.stop(); aether = null
        delay(1_000)
        if (lastProtocol != "masque" && !identityExists(lastProtocol)) {
            registerIdentities(lastProtocol)
        }
        aether = startAether(
            lastProtocol, "thorough", sni, transport, fragment,
            useFixedPeer = false, quickReconnect = false,
        )
        if (!awaitTraffic(XrayConfig.AETHER_SOCKS_PORT, 180_000) {
                aether?.isAlive == true
            }
        ) {
            LogBus.log(LogSource.SYSTEM, "بازیابی: Aether دوباره وصل نشد")
            return false
        }
        startXray(outbound)
        if (!awaitTraffic(XrayConfig.SOCKS_INBOUND_PORT, XRAY_TIMEOUT_MS) {
                xray?.isAlive == true && aether?.isAlive == true
            }
        ) {
            LogBus.log(LogSource.SYSTEM, "بازیابی: Xray از داخل Aether وصل نشد")
            return false
        }
        saveBestEndpoint(lastProtocol)
        setState(ConnectionState.Connected)
        startNotificationUpdater()
        return true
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
        scanJob?.cancel(); scanJob = null
        scanProcess?.stop(); scanProcess = null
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
        private const val DEFAULT_SNI = "www.cloudflare.com"
        private const val XRAY_TIMEOUT_MS = 90_000L
        private const val SCAN_SOCKS_PORT = 1821
        private const val SCAN_TIMEOUT_MS = 300_000L

        private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
        val state: StateFlow<ConnectionState> = _state.asStateFlow()
        private val _connectedAtMs = MutableStateFlow(0L)
        val connectedAtMsFlow: StateFlow<Long> = _connectedAtMs.asStateFlow()

        private val _endpointScan = MutableStateFlow(EndpointScanState())
        val endpointScan: StateFlow<EndpointScanState> = _endpointScan.asStateFlow()

        /** Real in-tunnel ping: timed HTTP request through Xray's SOCKS inbound. */
        suspend fun pingThroughTunnel(): Long? =
            SocksProbe.probe(XrayConfig.SOCKS_INBOUND_PORT, timeoutMs = 10_000)
    }
}
