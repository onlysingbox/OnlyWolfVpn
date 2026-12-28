package ir.onlywolf.vpn.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import ir.onlywolf.vpn.MainActivity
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
                val protocols = if (fallback) {
                    listOf(chosen) + listOf("masque", "wg", "gool").filter { it != chosen }
                } else {
                    listOf(chosen)
                }
                var aetherOk = false
                for ((index, protocol) in protocols.withIndex()) {
                    LogBus.log(
                        LogSource.SYSTEM,
                        "تلاش Aether با پروتکل ${protocolName(protocol)} و اسکن $scan" +
                            if (protocols.size > 1) " (${index + 1}/${protocols.size})" else "",
                    )
                    startAether(protocol, scan)
                    val timeout = if (protocols.size > 1) {
                        AETHER_FALLBACK_TIMEOUT_MS
                    } else {
                        AETHER_TIMEOUT_MS
                    }
                    if (awaitTraffic(XrayConfig.AETHER_SOCKS_PORT, timeout) {
                            aether?.isAlive == true
                        }
                    ) {
                        LogBus.log(
                            LogSource.SYSTEM,
                            "Aether با پروتکل ${protocolName(protocol)} وصل شد",
                        )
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
                setState(ConnectionState.Connected)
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
        alive: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!alive()) return false
            val ms = SocksProbe.probe(socksPort, timeoutMs = 8_000)
            if (ms != null) {
                LogBus.log(LogSource.SYSTEM, "تست ترافیک واقعی روی پورت $socksPort موفق (${ms}ms)")
                return true
            }
            delay(2_000)
        }
        return false
    }

    private fun protocolName(protocol: String): String = when (protocol) {
        "wg" -> "WireGuard"
        "gool" -> "Gool"
        else -> "MASQUE"
    }

    private fun startAether(protocol: String, scan: String) {
        val dir = File(filesDir, "aether").apply { mkdirs() }
        val bin = File(applicationInfo.nativeLibraryDir, "libaether.so")
        val protocolFlag = when (protocol) {
            "wg" -> "--wg"
            "gool" -> "--gool"
            else -> "--masque"
        }
        val scanFlag = if (scan in listOf("turbo", "balanced", "thorough", "stealth", "ironclad")) {
            scan
        } else {
            "turbo"
        }
        aether = CoreProcess(
            source = LogSource.AETHER,
            command = listOf(
                bin.absolutePath,
                protocolFlag, "--scan", scanFlag, "-4",
                "--bind", "127.0.0.1:${XrayConfig.AETHER_SOCKS_PORT}",
            ),
            workDir = dir,
            env = mapOf(
                "HOME" to dir.absolutePath,
                "TMPDIR" to cacheDir.absolutePath,
            ),
        ).also { it.start(scope) }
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
        // Loop prevention: our own package (and thus the core processes,
        // which run under the app uid) bypasses the VPN.
        runCatching { builder.addDisallowedApplication(packageName) }
            .onFailure { LogBus.log(LogSource.TUN, "addDisallowedApplication failed: $it") }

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
        // Logo as the notification icon (replaces the default warning
        // triangle). Android shows the small icon as a monochrome silhouette
        // in the status bar; the large icon shows the full-color logo in the
        // notification shade.
        val logoBitmap = runCatching {
            val b64 = assets.open("logo.webp.b64").bufferedReader().readText()
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("OnlyWolfVPN 🐺")
            .setContentText(text)
            .apply {
                if (logoBitmap != null) {
                    setSmallIcon(Icon.createWithBitmap(logoBitmap))
                    setLargeIcon(logoBitmap)
                } else {
                    setSmallIcon(android.R.drawable.stat_sys_warning)
                }
            }
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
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
        private const val XRAY_TIMEOUT_MS = 90_000L

        private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
        val state: StateFlow<ConnectionState> = _state.asStateFlow()

        /** Real in-tunnel ping: timed HTTP request through Xray's SOCKS inbound. */
        suspend fun pingThroughTunnel(): Long? =
            SocksProbe.probe(XrayConfig.SOCKS_INBOUND_PORT, timeoutMs = 10_000)
    }
}
