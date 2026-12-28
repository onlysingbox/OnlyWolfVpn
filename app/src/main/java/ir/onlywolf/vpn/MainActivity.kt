package ir.onlywolf.vpn

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.TrafficStats
import android.net.VpnService
import android.os.Process
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import ir.onlywolf.vpn.core.ConnectionState
import ir.onlywolf.vpn.core.LogBus
import ir.onlywolf.vpn.core.LogSource
import ir.onlywolf.vpn.core.Profile
import ir.onlywolf.vpn.core.ProfileParser
import ir.onlywolf.vpn.core.ProfileStore
import ir.onlywolf.vpn.service.WolfVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

// Neon blue palette matching the OnlyWolfVPN logo.
private val Cyan = Color(0xFF22D3EE)
private val Blue = Color(0xFF2563EB)
private val DeepBlue = Color(0xFF1E3A8A)
private val Green = Color(0xFF22C55E)
private val Teal = Color(0xFF14B8A6)
private val Orange = Color(0xFFF59E0B)
private val Red = Color(0xFFEF4444)

// Pinned core versions (kept in sync with .github/workflows/build.yml).
private const val AETHER_VERSION = "v2.5.0"
private const val XRAY_VERSION = "v26.11.9"
private const val HEV_COMMIT = "b6a06542"

private data class Palette(
    val bg: List<Color>,
    val card: Color,
    val cardSelected: Color,
    val text: Color,
    val subText: Color,
    val chipBg: Color,
    val barBg: Color,
)

private val DarkPalette = Palette(
    bg = listOf(Color(0xFF020617), Color(0xFF082F6B), Color(0xFF0B1E4B), Color(0xFF020617)),
    card = Color(0xFF0F2A5C),
    cardSelected = Color(0xFF155E9C),
    text = Color.White,
    subText = Color(0xFFBFDBFE),
    chipBg = Color(0xFF020617).copy(alpha = 0.55f),
    barBg = Color(0xFF071633),
)

private val LightPalette = Palette(
    bg = listOf(Color(0xFFE0F2FE), Color(0xFFBAE6FD), Color(0xFFEFF6FF), Color(0xFFDBEAFE)),
    card = Color.White,
    cardSelected = Color(0xFFBFDBFE),
    text = Color(0xFF0B1E4B),
    subText = Color(0xFF33507A),
    chipBg = Color.White.copy(alpha = 0.8f),
    barBg = Color(0xFFDBEAFE),
)

private data class Strings(
    val connectTab: String,
    val logsTab: String,
    val settingsTab: String,
    val profiles: String,
    val pingAll: String,
    val addConfig: String,
    val configLabel: String,
    val add: String,
    val cancel: String,
    val delete: String,
    val noProfiles: String,
    val pingTunnel: String,
    val pinging: String,
    val timeout: String,
    val connected: String,
    val connecting: String,
    val disconnected: String,
    val logs: String,
    val clear: String,
    val all: String,
    val theme: String,
    val dark: String,
    val light: String,
    val language: String,
    val versions: String,
    val aetherProtocol: String,
    val scanMode: String,
    val autoFallback: String,
    val fallbackHint: String,
    val appVersion: String,
    val aetherVersion: String,
    val xrayVersion: String,
    val hevVersion: String,
    val system: String,
    val aetherSni: String,
    val sniHint: String,
    val sniInvalid: String,
    val masqueTransport: String,
    val transportHint: String,
    val fragment: String,
    val splitTunnel: String,
    val splitHint: String,
    val splitSearch: String,
    val splitNone: String,
    val splitReconnect: String,
    val endpointTitle: String,
    val endpointHint: String,
    val masqueEndpoint: String,
    val wgEndpoint: String,
    val findBest: String,
    val findBestMasque: String,
    val findBestWg: String,
    val findBestHint: String,
    val bestEndpoint: String,
    val useBest: String,
    val endpointInvalid: String,
)

private val FaStrings = Strings(
    connectTab = "اتصال",
    logsTab = "لاگ",
    settingsTab = "تنظیمات",
    profiles = "پروفایل‌ها",
    pingAll = "تست پینگ همه",
    addConfig = "افزودن کانفیگ",
    configLabel = "کانفیگ VLESS / VMess / Trojan / Shadowsocks",
    add = "افزودن",
    cancel = "انصراف",
    delete = "حذف",
    noProfiles = "هنوز پروفایلی نیست؛ با دکمه + کانفیگ Xray رو اضافه کن",
    pingTunnel = "تست پینگ داخل تونل",
    pinging = "در حال تست پینگ…",
    timeout = "تایم‌اوت",
    connected = "متصل",
    connecting = "در حال اتصال…",
    disconnected = "قطع",
    logs = "لاگ‌ها",
    clear = "پاک‌کردن",
    all = "همه",
    theme = "تم برنامه",
    dark = "تیره",
    light = "روشن",
    language = "زبان",
    versions = "نسخه‌ها",
    aetherProtocol = "پروتکل Aether",
    scanMode = "حالت اسکن Aether",
    autoFallback = "تلاش خودکار پروتکل‌های دیگر",
    fallbackHint = "اگه پروتکل انتخابی وصل نشد (مثلاً MASQUE روی ایرانسل)، خودکار WireGuard و Gool رو هم امتحان می‌کنه",
    appVersion = "نسخه برنامه",
    aetherVersion = "نسخه Aether",
    xrayVersion = "نسخه Xray",
    hevVersion = "نسخه hev-socks5-tunnel",
    system = "سیستم",
    aetherSni = "SNI اتر (MASQUE)",
    sniHint = "خالی = پیش‌فرض www.cloudflare.com؛ مثلاً consumer-masque.cloudflareclient.com",
    sniInvalid = "SNI معتبر نیست؛ فقط نام دامنه بنویس",
    masqueTransport = "ترنسپورت MASQUE",
    transportHint = "Nothing یعنی پیش‌فرض خود Aether (برای WireGuard و بقیه که H2/H3 نمی‌خوان). H3 روی QUIC/UDP و H2 روی TCP/TLS؛ اگه H3 وصل نشد H2 رو امتحان کن",
    fragment = "فرگمنت TLS (H2 + ثبت‌نام WARP همه پروتکل‌ها)",
    splitTunnel = "اسپلیت تونل (فقط اپ‌های انتخابی)",
    splitHint = "فقط اپ‌هایی که تیک می‌زنی از فیلترشکن عبور می‌کنن؛ بقیه با اینترنت عادی و بدون فیلترشکن کار می‌کنن",
    splitSearch = "جستجوی اپ…",
    splitNone = "هیچ اپی انتخاب نشده؛ همه اپ‌ها از فیلترشکن عبور می‌کنن",
    splitReconnect = "تغییر انتخاب‌ها بعد از قطع و وصل دوباره اعمال می‌شه",
    endpointTitle = "اندپوینت Aether (Find Best Endpoint)",
    endpointHint = "خالی = Aether خودش اسکن می‌کنه. اندپوینت ثابت به شکل ip:port بنویس، مثلاً 162.159.199.1:443 برای MASQUE و 162.159.192.1:2408 برای WireGuard",
    masqueEndpoint = "اندپوینت MASQUE (ip:port)",
    wgEndpoint = "اندپوینت WireGuard (ip:port)",
    findBest = "Find Best Endpoint — پیدا کردن بهترین اندپوینت",
    findBestMasque = "Find Best Endpoint برای MASQUE",
    findBestWg = "Find Best Endpoint برای WireGuard",
    findBestHint = "دکمه هر پروتکل جدا اسکن می‌کنه؛ پیشرفت اینجا دیده می‌شه و اندپوینت پیدا‌شده خودکار توی فیلد همان پروتکل نوشته و ذخیره می‌شه",
    bestEndpoint = "بهترین اندپوینت پیدا‌شده",
    useBest = "ثابت کردن این اندپوینت",
    endpointInvalid = "فرمت درست ip:port هست",
)

private val EnStrings = Strings(
    connectTab = "Connection",
    logsTab = "Logs",
    settingsTab = "Settings",
    profiles = "Profiles",
    pingAll = "Ping all",
    addConfig = "Add config",
    configLabel = "VLESS / VMess / Trojan / Shadowsocks config",
    add = "Add",
    cancel = "Cancel",
    delete = "Delete",
    noProfiles = "No profiles yet; tap + to add an Xray config",
    pingTunnel = "In-tunnel ping test",
    pinging = "Pinging…",
    timeout = "Timeout",
    connected = "Connected",
    connecting = "Connecting…",
    disconnected = "Disconnected",
    logs = "Logs",
    clear = "Clear",
    all = "All",
    theme = "App theme",
    dark = "Dark",
    light = "Light",
    language = "Language",
    versions = "Versions",
    aetherProtocol = "Aether protocol",
    scanMode = "Aether scan mode",
    autoFallback = "Auto-try other protocols",
    fallbackHint = "If the chosen protocol fails (e.g. MASQUE on Irancell), automatically try WireGuard and Gool too",
    appVersion = "App version",
    aetherVersion = "Aether version",
    xrayVersion = "Xray version",
    hevVersion = "hev-socks5-tunnel version",
    system = "System",
    aetherSni = "Aether SNI (MASQUE)",
    sniHint = "Empty = default www.cloudflare.com; e.g. consumer-masque.cloudflareclient.com",
    sniInvalid = "Invalid SNI; enter a hostname only",
    masqueTransport = "MASQUE transport",
    transportHint = "Nothing = Aether default (for WireGuard etc. that need no H2/H3). H3 is QUIC/UDP, H2 is TCP/TLS; if H3 fails try H2",
    fragment = "TLS fragmentation (H2 + WARP registration, all protocols)",
    splitTunnel = "Split tunnel (selected apps only)",
    splitHint = "Only checked apps go through the VPN; other apps use direct internet normally",
    splitSearch = "Search apps…",
    splitNone = "No apps selected; all apps will go through the VPN",
    splitReconnect = "Selection changes apply after reconnecting",
    endpointTitle = "Aether endpoint (Find Best Endpoint)",
    endpointHint = "Empty = Aether scans itself. Fixed endpoint as ip:port, e.g. 162.159.199.1:443 for MASQUE, 162.159.192.1:2408 for WireGuard",
    masqueEndpoint = "MASQUE endpoint (ip:port)",
    wgEndpoint = "WireGuard endpoint (ip:port)",
    findBest = "Find Best Endpoint",
    findBestMasque = "Find Best Endpoint (MASQUE)",
    findBestWg = "Find Best Endpoint (WireGuard)",
    findBestHint = "Each protocol button scans separately now; progress shows here and the found endpoint is filled into that protocol field and saved automatically",
    bestEndpoint = "Best endpoint found",
    useBest = "Pin this endpoint",
    endpointInvalid = "Use ip:port format",
)

private fun stateLabel(state: ConnectionState, fa: Boolean): String = when (state) {
    ConnectionState.Idle -> if (fa) "قطع" else "Disconnected"
    ConnectionState.StartingAether -> if (fa) "در حال اتصال Aether…" else "Connecting Aether…"
    ConnectionState.StartingXray -> if (fa) "در حال اتصال Xray…" else "Connecting Xray…"
    ConnectionState.StartingPsiphon -> if (fa) "در حال اتصال سایفون…" else "Connecting Psiphon…"
    ConnectionState.StartingTor -> if (fa) "در حال اتصال تور…" else "Connecting Tor…"
    ConnectionState.StartingProxy -> if (fa) "در حال اتصال پروکسی اول…" else "Connecting first-hop proxy…"
    ConnectionState.StartingTun -> if (fa) "در حال فعال‌کردن TUN…" else "Activating TUN…"
    ConnectionState.Connected -> if (fa) "متصل" else "Connected"
    is ConnectionState.Recovering ->
        if (fa) "در حال بازیابی اتصال…" else "Reconnecting…"
    is ConnectionState.KillSwitch ->
        if (fa) "Kill switch فعال — ترافیک بلاک شده" else "Kill switch active — traffic blocked"
    is ConnectionState.Error ->
        if (fa) "خطا در مرحله ${state.stage}" else "Error at stage ${state.stage}"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent { WolfApp() }
    }
}

@Composable
private fun WolfApp() {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }
    var dark by remember { mutableStateOf(prefs.getBoolean("dark", true)) }
    var fa by remember { mutableStateOf(prefs.getString("lang", "en") != "en") }
    var aetherProtocol by remember {
        // Auto default (one-time migration for existing installs).
        if (!prefs.getBoolean("aether_auto_default_v1", false)) {
            prefs.edit().putString("aether_protocol", "auto")
                .putBoolean("aether_auto_default_v1", true).apply()
        }
        mutableStateOf(prefs.getString("aether_protocol", "auto") ?: "auto")
    }
    var aetherScan by remember { mutableStateOf(prefs.getString("aether_scan", "balanced") ?: "balanced") }
    var aetherFallback by remember { mutableStateOf(prefs.getBoolean("aether_fallback", true)) }
    var aetherSni by remember { mutableStateOf(prefs.getString("aether_sni", "") ?: "") }
    var aetherTransport by remember { mutableStateOf(prefs.getString("aether_transport", "h3") ?: "h3") }
    var aetherFragment by remember { mutableStateOf(prefs.getBoolean("aether_fragment", true)) }
    var engine by remember { mutableStateOf(prefs.getString("engine", "xray") ?: "xray") }
    var proxyEnabled by remember { mutableStateOf(prefs.getBoolean("proxy_enabled", false)) }
    var proxyType by remember { mutableStateOf(prefs.getString("proxy_type", "socks5") ?: "socks5") }
    var proxyHost by remember { mutableStateOf(prefs.getString("proxy_host", "") ?: "") }
    var proxyPort by remember { mutableStateOf(prefs.getString("proxy_port", "") ?: "") }
    var proxyUser by remember { mutableStateOf(prefs.getString("proxy_user", "") ?: "") }
    var proxyPass by remember { mutableStateOf(prefs.getString("proxy_pass", "") ?: "") }
    var proxyTls by remember { mutableStateOf(prefs.getBoolean("proxy_tls", false)) }
    var proxyInsecure by remember { mutableStateOf(prefs.getBoolean("proxy_insecure", false)) }
    var proxySni by remember { mutableStateOf(prefs.getString("proxy_sni", "") ?: "") }
    var proxySocksVersion by remember { mutableStateOf(prefs.getString("proxy_socks_version", "5") ?: "5") }
    var psiphonRegion by remember { mutableStateOf(prefs.getString("psiphon_region", "") ?: "") }
    var torRegion by remember { mutableStateOf(prefs.getString("tor_region", "") ?: "") }
    val psiphonRegions = remember {
        (prefs.getString("psiphon_regions", "") ?: "").split(",").filter { it.isNotBlank() }
    }
    var peerMasque by remember { mutableStateOf(prefs.getString("aether_peer_masque", "") ?: "") }
    var peerWg by remember { mutableStateOf(prefs.getString("aether_peer_wg", "") ?: "") }
    var bestEndpoint by remember { mutableStateOf(prefs.getString("aether_best_endpoint", "") ?: "") }
    var bestProtocol by remember { mutableStateOf(prefs.getString("aether_best_protocol", "") ?: "") }
    var splitTunnel by remember { mutableStateOf(prefs.getBoolean("split_tunnel", false)) }
    var splitApps by remember {
        mutableStateOf(prefs.getStringSet("split_apps", emptySet())?.toSet() ?: emptySet())
    }
    val palette = if (dark) DarkPalette else LightPalette
    val strings = if (fa) FaStrings else EnStrings

    val store = remember { ProfileStore(context.applicationContext) }
    val profiles by store.profiles.collectAsState(initial = emptyList())
    val selectedId by store.selectedId.collectAsState(initial = null)
    val state by WolfVpnService.state.collectAsState()
    val endpointScan by WolfVpnService.endpointScan.collectAsState()
    LaunchedEffect(endpointScan.endpoint, endpointScan.protocol) {
        if (endpointScan.endpoint.isNotBlank()) {
            if (endpointScan.protocol == "wg") peerWg = endpointScan.endpoint
            else peerMasque = endpointScan.endpoint
            bestEndpoint = endpointScan.endpoint
            bestProtocol = endpointScan.protocol
        }
    }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }

    fun startVpn(profile: Profile?) {
        val intent = Intent(context, WolfVpnService::class.java).apply {
            action = WolfVpnService.ACTION_CONNECT
            putExtra(WolfVpnService.EXTRA_OUTBOUND_JSON, profile?.outboundJson ?: "")
        }
        ContextCompat.startForegroundService(context, intent)
    }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            scope.launch {
                val list = store.profiles.first()
                val sel = store.selectedId.first()
                startVpn(list.firstOrNull { it.id == sel })
            }
        }
    }

    val selectedProfile = profiles.firstOrNull { it.id == selectedId }

    MaterialTheme(
        colorScheme = if (dark) {
            darkColorScheme(primary = Cyan, background = palette.bg.first(), surface = palette.card)
        } else {
            lightColorScheme(primary = Blue, background = palette.bg.first(), surface = palette.card)
        },
    ) {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (fa) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
            Surface(modifier = Modifier.fillMaxSize(), color = palette.bg.first()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Brush.verticalGradient(palette.bg))
                        // targetSdk 35 is edge-to-edge: keep content below
                        // the status bar; BottomBar adds navigationBarsPadding
                        // so the tabs sit above the system navigation bar.
                        .statusBarsPadding(),
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        when (tab) {
                            0 -> HomeScreen(
                                palette = palette,
                                strings = strings,
                                fa = fa,
                                state = state,
                                profiles = profiles,
                                selectedId = selectedId,
                                engine = engine,
                                onEngineChange = {
                                    engine = it
                                    prefs.edit().putString("engine", it).apply()
                                },
                                aetherProtocol = aetherProtocol,
                                onAetherProtocolChange = {
                                    aetherProtocol = it
                                    prefs.edit().putString("aether_protocol", it).apply()
                                },
                                proxyEnabled = proxyEnabled,
                                onOpenSettings = { tab = 1 },
                                onConnectClick = {
                                    when {
                                        state.isUp || state.isBusy -> {
                                            val intent = Intent(
                                                context, WolfVpnService::class.java
                                            ).apply {
                                                action = WolfVpnService.ACTION_DISCONNECT
                                            }
                                            context.startService(intent)
                                        }
                                        engine == "xray" && selectedProfile == null -> showAddDialog = true
                                        else -> {
                                            val prepare = VpnService.prepare(context)
                                            if (prepare != null) {
                                                vpnPermissionLauncher.launch(prepare)
                                            } else {
                                                startVpn(selectedProfile)
                                            }
                                        }
                                    }
                                },
                                onAddClick = { showAddDialog = true },
                                onSelect = { scope.launch { store.select(it) } },
                                onDelete = { id ->
                                    scope.launch {
                                        store.saveAll(profiles.filterNot { it.id == id })
                                        if (selectedId == id) store.select(null)
                                    }
                                },
                            )
                            2 -> OutputScreen(
                                palette = palette, fa = fa,
                                engine = engine,
                                onEngineChange = {
                                    engine = it
                                    prefs.edit().putString("engine", it).apply()
                                },
                                profiles = profiles,
                                selectedId = selectedId,
                                psiphonRegion = psiphonRegion,
                                psiphonRegions = psiphonRegions,
                                onPsiphonRegionChange = {
                                    psiphonRegion = it
                                    prefs.edit().putString("psiphon_region", it).apply()
                                },
                                torRegion = torRegion,
                                onTorRegionChange = {
                                    torRegion = it
                                    prefs.edit().putString("tor_region", it).apply()
                                },
                                onAddClick = { showAddDialog = true },
                                onSelect = { scope.launch { store.select(it) } },
                                onDelete = { id ->
                                    scope.launch {
                                        store.saveAll(profiles.filterNot { it.id == id })
                                        if (selectedId == id) store.select(null)
                                    }
                                },
                            )
                            3 -> LogsScreen(palette = palette, strings = strings, fa = fa)
                            else -> SettingsScreen(
                                section = if (tab == 1) "input" else "settings",
                                palette = palette,
                                strings = strings,
                                dark = dark,
                                fa = fa,
                                onDarkChange = {
                                    dark = it
                                    prefs.edit().putBoolean("dark", it).apply()
                                },
                                onFaChange = {
                                    fa = it
                                    prefs.edit().putString("lang", if (it) "fa" else "en").apply()
                                },
                                aetherProtocol = aetherProtocol,
                                onProtocolChange = {
                                    aetherProtocol = it
                                    prefs.edit().putString("aether_protocol", it).apply()
                                },
                                aetherScan = aetherScan,
                                onScanChange = {
                                    aetherScan = it
                                    prefs.edit().putString("aether_scan", it).apply()
                                },
                                aetherFallback = aetherFallback,
                                onFallbackChange = {
                                    aetherFallback = it
                                    prefs.edit().putBoolean("aether_fallback", it).apply()
                                },
                                aetherSni = aetherSni,
                                onSniChange = {
                                    aetherSni = it
                                    prefs.edit().putString("aether_sni", it.trim()).apply()
                                },
                                aetherTransport = aetherTransport,
                                onTransportChange = {
                                    aetherTransport = it
                                    prefs.edit().putString("aether_transport", it).apply()
                                },
                                aetherFragment = aetherFragment,
                                onFragmentChange = {
                                    aetherFragment = it
                                    prefs.edit().putBoolean("aether_fragment", it).apply()
                                },
                                proxyEnabled = proxyEnabled,
                                onOpenSettings = { tab = 1 },
                                onProxyEnabledChange = {
                                    proxyEnabled = it
                                    prefs.edit().putBoolean("proxy_enabled", it).apply()
                                },
                                proxyType = proxyType,
                                onProxyTypeChange = {
                                    proxyType = it
                                    prefs.edit().putString("proxy_type", it).apply()
                                },
                                proxyHost = proxyHost,
                                onProxyHostChange = {
                                    proxyHost = it
                                    prefs.edit().putString("proxy_host", it.trim()).apply()
                                },
                                proxyPort = proxyPort,
                                onProxyPortChange = {
                                    proxyPort = it
                                    prefs.edit().putString("proxy_port", it.trim()).apply()
                                },
                                proxyUser = proxyUser,
                                onProxyUserChange = {
                                    proxyUser = it
                                    prefs.edit().putString("proxy_user", it.trim()).apply()
                                },
                                proxyPass = proxyPass,
                                onProxyPassChange = {
                                    proxyPass = it
                                    prefs.edit().putString("proxy_pass", it).apply()
                                },
                                proxyTls = proxyTls,
                                onProxyTlsChange = {
                                    proxyTls = it
                                    prefs.edit().putBoolean("proxy_tls", it).apply()
                                },
                                proxyInsecure = proxyInsecure,
                                onProxyInsecureChange = {
                                    proxyInsecure = it
                                    prefs.edit().putBoolean("proxy_insecure", it).apply()
                                },
                                proxySni = proxySni,
                                onProxySniChange = {
                                    proxySni = it
                                    prefs.edit().putString("proxy_sni", it.trim()).apply()
                                },
                                proxySocksVersion = proxySocksVersion,
                                onProxySocksVersionChange = {
                                    proxySocksVersion = it
                                    prefs.edit().putString("proxy_socks_version", it).apply()
                                },
                                peerMasque = peerMasque,
                                onPeerMasqueChange = {
                                    peerMasque = it
                                    prefs.edit().putString("aether_peer_masque", it.trim()).apply()
                                },
                                peerWg = peerWg,
                                onPeerWgChange = {
                                    peerWg = it
                                    prefs.edit().putString("aether_peer_wg", it.trim()).apply()
                                },
                                bestEndpoint = bestEndpoint,
                                bestProtocol = bestProtocol,
                                endpointScan = endpointScan,
                                onFindBest = { proto ->
                                    // Start the scan NOW in the service;
                                    // progress/result stream back via
                                    // WolfVpnService.endpointScan.
                                    val intent = Intent(
                                        context, WolfVpnService::class.java
                                    ).apply {
                                        action = WolfVpnService.ACTION_FIND_BEST
                                        putExtra(
                                            WolfVpnService.EXTRA_PROTOCOL,
                                            proto,
                                        )
                                    }
                                    ContextCompat.startForegroundService(context, intent)
                                },
                                onCancelFindBest = {
                                    val intent = Intent(
                                        context, WolfVpnService::class.java
                                    ).apply {
                                        action = WolfVpnService.ACTION_CANCEL_FIND_BEST
                                    }
                                    context.startService(intent)
                                },
                                onUseBest = {
                                    if (bestProtocol == "wg" || bestProtocol == "gool-classic") {
                                        peerWg = bestEndpoint
                                        prefs.edit().putString("aether_peer_wg", bestEndpoint).apply()
                                    } else {
                                        peerMasque = bestEndpoint
                                        prefs.edit().putString("aether_peer_masque", bestEndpoint).apply()
                                    }
                                },
                                splitTunnel = splitTunnel,
                                onSplitTunnelChange = {
                                    splitTunnel = it
                                    prefs.edit().putBoolean("split_tunnel", it).apply()
                                },
                                splitApps = splitApps,
                                onSplitAppsChange = {
                                    splitApps = it
                                    prefs.edit().putStringSet("split_apps", it).apply()
                                },
                            )
                        }
                    }
                    BottomBar(
                        palette = palette,
                        strings = strings,
                        tab = tab,
                        onTab = { tab = it },
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddProfileDialog(
            palette = palette,
            strings = strings,
            fa = fa,
            onDismiss = { showAddDialog = false },
            onAdd = { link ->
                runCatching { ProfileParser.parse(link) }.map { profile ->
                    scope.launch {
                        store.saveAll(profiles + profile)
                        store.select(profile.id)
                    }
                    showAddDialog = false
                    Unit
                }
            },
        )
    }
}

/** Bottom tabs LTR: Connection, Input, Output, Logs, Settings. */
@Composable
private fun BottomBar(
    palette: Palette,
    strings: Strings,
    tab: Int,
    onTab: (Int) -> Unit,
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.barBg)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val fa = strings.connectTab == "اتصال"
            val labels = listOf(
                strings.connectTab,
                if (fa) "ورودی" else "Input",
                if (fa) "خروجی" else "Output",
                strings.logsTab, strings.settingsTab,
            )
            labels.forEachIndexed { index, label ->
                val selected = tab == index
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (selected) Brush.linearGradient(listOf(Cyan, Blue))
                            else Brush.linearGradient(listOf(palette.card, palette.card))
                        )
                        .clickable { onTab(index) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        color = if (selected) Color.White else palette.subText,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeScreen(
    palette: Palette,
    strings: Strings,
    fa: Boolean,
    state: ConnectionState,
    profiles: List<Profile>,
    selectedId: String?,
    engine: String,
    onEngineChange: (String) -> Unit,
    aetherProtocol: String,
    onAetherProtocolChange: (String) -> Unit,
    proxyEnabled: Boolean,
    onOpenSettings: () -> Unit,
    onConnectClick: () -> Unit,
    onAddClick: () -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tunnelPingMs by remember { mutableStateOf<Long?>(null) }
    var pinging by remember { mutableStateOf(false) }
    var downRate by remember { mutableStateOf(0L) }
    var upRate by remember { mutableStateOf(0L) }
    var profilePings by remember { mutableStateOf<Map<String, Long?>>(emptyMap()) }
    val connectedAtMs by WolfVpnService.connectedAtMsFlow.collectAsState()
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state, connectedAtMs) {
        while (state is ConnectionState.Connected && connectedAtMs > 0L) {
            nowMs = System.currentTimeMillis()
            delay(1_000)
        }
    }
    var pingingProfiles by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pageDialog by remember { mutableStateOf<String?>(null) }

    fun pingProfile(profile: Profile) {
        if (profile.id in pingingProfiles) return
        pingingProfiles = pingingProfiles + profile.id
        scope.launch {
            val ms = tcpPingMs(profile)
            profilePings = profilePings + (profile.id to ms)
            pingingProfiles = pingingProfiles - profile.id
        }
    }

    LaunchedEffect(profiles.map { it.id }) {
        profiles.filter { it.id !in profilePings }.forEach { pingProfile(it) }
    }

    fun pingTunnel() {
        if (pinging) return
        pinging = true
        scope.launch {
            tunnelPingMs = WolfVpnService.pingThroughTunnel()
            pinging = false
        }
    }

    LaunchedEffect(state) {
        if (state is ConnectionState.Connected) pingTunnel()
        if (state is ConnectionState.Idle) tunnelPingMs = null
    }

    // Live upload/download rates (same TrafficStats uid source as the
    // notification; cores run under the app uid).
    LaunchedEffect(state) {
        if (state !is ConnectionState.Connected) {
            downRate = 0L; upRate = 0L
            return@LaunchedEffect
        }
        fun rx() = TrafficStats.getUidRxBytes(Process.myUid()).let { if (it < 0) 0L else it }
        fun tx() = TrafficStats.getUidTxBytes(Process.myUid()).let { if (it < 0) 0L else it }
        var lastRx = rx(); var lastTx = tx(); var lastMs = System.currentTimeMillis()
        while (true) {
            delay(2_000)
            val now = System.currentTimeMillis()
            val curRx = rx(); val curTx = tx()
            val dt = (now - lastMs).coerceAtLeast(1L)
            downRate = ((curRx - lastRx).coerceAtLeast(0L) * 1000L) / dt
            upRate = ((curTx - lastTx).coerceAtLeast(0L) * 1000L) / dt
            lastRx = curRx; lastTx = curTx; lastMs = now
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Header: logo top-left, title center.
        Box(modifier = Modifier.fillMaxWidth().height(64.dp)) {
            LogoImage(
                modifier = Modifier
                    .align(AbsoluteAlignment.TopLeft)
                    .size(60.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, Cyan.copy(alpha = 0.7f), RoundedCornerShape(14.dp)),
            )
            Text(
                "OnlyWolfVPN",
                color = palette.text,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        Spacer(Modifier.height(18.dp))

        // Like Omid's screenshot: vertical oval selectors beside the
        // connect circle. Left = Aether protocol, right = engine
        // (Xray / Psiphon / Tor / Aether). Forced LTR so left/right
        // stay put in Persian mode too.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OvalSelector(
                    palette = palette,
                    options = listOf(
                        OvalOption("auto", "⚡", "Auto"),
                        OvalOption("masque", "◎", "MASQUE"),
                        OvalOption("wg", "⬢", "WG"),
                        OvalOption("gool", "⇥", "Gool"),
                    ),
                    selected = aetherProtocol,
                    enabled = !state.isBusy && !state.isUp,
                    onSelect = onAetherProtocolChange,
                )
                ConnectButton(state = state, fa = fa, onClick = onConnectClick)
                OvalSelector(
                    palette = palette,
                    options = listOf(
                        OvalOption("xray", "✕", "Xray"),
                        OvalOption("psiphon", "Ψ", "Psiphon"),
                        OvalOption("tor", "🧅", "Tor"),
                        OvalOption("aether", "⬢", "Aether"),
                        OvalOption("proxy", "⇄", "Proxy"),
                    ),
                    selected = engine,
                    enabled = !state.isBusy && !state.isUp,
                    onSelect = onEngineChange,
                )
            }
        }

        if (state is ConnectionState.Connected && connectedAtMs > 0L) {
            val totalSec = ((nowMs - connectedAtMs).coerceAtLeast(0L)) / 1000
            val timerText = if (totalSec >= 3600) {
                String.format("%d:%02d:%02d", totalSec / 3600, (totalSec % 3600) / 60, totalSec % 60)
            } else {
                String.format("%02d:%02d", totalSec / 60, totalSec % 60)
            }
            Text(
                if (fa) "⏱ مدت اتصال: $timerText" else "⏱ Connected: $timerText",
                color = Green,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        Spacer(Modifier.height(10.dp))

        // Three small boxes: right = download, middle = tunnel ping,
        // left = upload (forced LTR so positions stay as requested).
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatBox(
                    label = if (fa) "⬆ آپلود" else "⬆ Upload",
                    value = "${formatRate(upRate)}/s",
                    palette = palette,
                )
                StatBox(
                    label = if (fa) "پینگ تونل" else "Tunnel ping",
                    value = when {
                        pinging -> "…"
                        tunnelPingMs != null -> "${tunnelPingMs}ms"
                        else -> "—"
                    },
                    palette = palette,
                    valueColor = when {
                        tunnelPingMs == null -> palette.subText
                        tunnelPingMs!! < 200 -> Green
                        tunnelPingMs!! < 600 -> Orange
                        else -> Red
                    },
                    onClick = { pingTunnel() },
                )
                StatBox(
                    label = if (fa) "⬇ دانلود" else "⬇ Download",
                    value = "${formatRate(downRate)}/s",
                    palette = palette,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        val engineActive = state is ConnectionState.StartingXray ||
            state is ConnectionState.StartingPsiphon ||
            state is ConnectionState.StartingTor
        val firstDone = engineActive || state is ConnectionState.StartingTun || state.isUp
        val engineDone = state is ConnectionState.StartingTun || state.isUp
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            StageStatus(strings, if (proxyEnabled && engine != "aether") "Proxy" else "Aether",
                state is ConnectionState.StartingAether ||
                    state is ConnectionState.StartingProxy, firstDone)
            StageStatus(strings, engine.replaceFirstChar { it.uppercase() },
                engineActive, engineDone)
            StageStatus(strings, "TUN", state is ConnectionState.StartingTun,
                state is ConnectionState.Connected)
        }
        Text(
            stateLabel(state, fa),
            color = when {
                state is ConnectionState.Connected -> Green
                state is ConnectionState.KillSwitch || state is ConnectionState.Error -> Red
                state.isBusy || state is ConnectionState.Recovering -> Orange
                else -> palette.subText
            },
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (state is ConnectionState.Error) {
            Text(state.message, color = Red, fontSize = 12.sp, textAlign = TextAlign.Center)
        }
        if (state is ConnectionState.KillSwitch) {
            Text(
                if (fa) "${state.reason} — اینترنت مستقیم وصل نشده؛ ترافیک بلاک است."
                else "${state.reason} — direct internet is not connected; traffic is blocked.",
                color = Red,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.height(10.dp))

        Spacer(Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                strings.profiles,
                color = palette.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { profiles.forEach { pingProfile(it) } },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.padding(end = 8.dp),
            ) {
                Text(strings.pingAll, fontSize = 12.sp)
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Cyan, Blue)))
                    .clickable { onAddClick() },
                contentAlignment = Alignment.Center,
            ) {
                Text("+", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(Modifier.height(8.dp))

        if (profiles.isEmpty()) {
            Text(
                strings.noProfiles,
                color = palette.subText,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(profiles, key = { it.id }) { profile ->
                    val selected = profile.id == selectedId
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(profile.id) }
                            .then(
                                if (selected) Modifier.border(
                                    2.dp, Cyan, RoundedCornerShape(14.dp)
                                ) else Modifier
                            ),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (selected) palette.cardSelected else palette.card,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (selected) "✓" else "○",
                                color = if (selected) Cyan else palette.subText,
                                fontSize = 18.sp,
                                modifier = Modifier.padding(horizontal = 6.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        profile.name,
                                        color = palette.text,
                                        fontSize = 15.sp,
                                        fontWeight = if (selected) {
                                            FontWeight.Bold
                                        } else {
                                            FontWeight.Normal
                                        },
                                    )
                                    val pingMs = profilePings[profile.id]
                                    val pingValue = pingMs ?: -2L
                                    val pingText = when {
                                        profile.id in pingingProfiles -> "…"
                                        pingMs == null -> "—"
                                        pingValue < 0 -> strings.timeout
                                        else -> "${pingMs}ms"
                                    }
                                    val pingColor = when {
                                        pingMs == null || profile.id in pingingProfiles ->
                                            palette.subText
                                        pingValue < 0 -> Red
                                        pingValue < 200 -> Green
                                        pingValue < 600 -> Orange
                                        else -> Red
                                    }
                                    Text(
                                        pingText,
                                        color = pingColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .padding(start = 8.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(palette.chipBg)
                                            .clickable { pingProfile(profile) }
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                                Text(
                                    profile.protocol.uppercase(),
                                    color = Cyan,
                                    fontSize = 11.sp,
                                )
                            }
                            Button(
                                onClick = { onDelete(profile.id) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Red.copy(alpha = 0.85f),
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text(strings.delete, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }

    // Page opened by tapping an oval option.
    when (pageDialog) {
        "xray" -> AlertDialog(
            onDismissRequest = { pageDialog = null },
            title = { Text(if (fa) "پروفایل‌های Xray" else "Xray profiles") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (profiles.isEmpty()) {
                        Text(if (fa) "پروفایلی نیست؛ با + کانفیگ اضافه کن."
                            else "No profiles yet; add a config with +.")
                    }
                    profiles.forEach { profile ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable { onSelect(profile.id); pageDialog = null },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (profile.id == selectedId) "✓ " else "○ ",
                                color = Cyan, fontSize = 16.sp)
                            Column {
                                Text(profile.name, fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold)
                                Text(profile.protocol.uppercase(),
                                    color = Cyan, fontSize = 11.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pageDialog = null; onAddClick() }) {
                    Text(if (fa) "افزودن کانفیگ" else "Add config")
                }
            },
            dismissButton = {
                TextButton(onClick = { pageDialog = null }) {
                    Text(if (fa) "بستن" else "Close")
                }
            },
        )
        "psiphon", "tor" -> AlertDialog(
            onDismissRequest = { pageDialog = null },
            title = { Text(if (pageDialog == "psiphon") "Psiphon" else "Tor") },
            text = {
                Text(
                    if (pageDialog == "psiphon") {
                        if (fa) "اول هاپ اول (Aether یا پروکسی) وصل می‌شود، بعد سایفون از داخل آن و TUN آخر. کانفیگ Xray لازم نیست."
                        else "First hop (Aether or proxy) connects first, then Psiphon through it, TUN last. No Xray config needed."
                    } else {
                        if (fa) "اول هاپ اول (Aether یا پروکسی) وصل می‌شود، بعد تور از داخل آن و TUN آخر. کانفیگ Xray لازم نیست؛ تور کندتر است."
                        else "First hop (Aether or proxy) connects first, then Tor through it, TUN last. No Xray config needed; Tor is slower."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { pageDialog = null; onOpenSettings() }) {
                    Text(if (fa) "تنظیمات" else "Settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { pageDialog = null }) {
                    Text(if (fa) "بستن" else "Close")
                }
            },
        )
    }
}

@Composable
private fun StatBox(
    label: String,
    value: String,
    palette: Palette,
    valueColor: Color = Cyan,
    onClick: (() -> Unit)? = null,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(palette.chipBg)
            .border(1.dp, Cyan.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(label, color = palette.subText, fontSize = 10.sp)
        Text(value, color = valueColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

private fun formatRate(bytesPerSec: Long): String = when {
    bytesPerSec >= 1_048_576L -> String.format("%.1f MB", bytesPerSec / 1_048_576.0)
    bytesPerSec >= 1024L -> String.format("%.1f KB", bytesPerSec / 1024.0)
    else -> "$bytesPerSec B"
}


private data class OvalOption(val id: String, val icon: String, val label: String)

/** Vertical oval selector like Omid's screenshot: dark pill, icons
 *  stacked, selected one highlighted teal with its label. */
@Composable
private fun OvalSelector(
    palette: Palette,
    options: List<OvalOption>,
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(40.dp))
            .background(Color(0xFF0B1E3A).copy(alpha = 0.85f))
            .border(1.dp, Cyan.copy(alpha = 0.35f), RoundedCornerShape(40.dp))
            .padding(horizontal = 6.dp, vertical = 12.dp),
    ) {
        options.forEach { option ->
            val isSelected = option.id == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clip(RoundedCornerShape(28.dp))
                    .background(
                        if (isSelected) Brush.verticalGradient(listOf(Teal, Color(0xFF0F766E)))
                        else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
                    )
                    .clickable(enabled = enabled) { onSelect(option.id) }
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            ) {
                Text(
                    option.icon,
                    color = if (isSelected) Color.White else Cyan.copy(alpha = 0.85f),
                    fontSize = if (isSelected) 23.sp else 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (isSelected) {
                    Text(option.label, color = Color.White, fontSize = 10.sp,
                        fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun ConnectButton(state: ConnectionState, fa: Boolean, onClick: () -> Unit) {
    val colors = when {
        state is ConnectionState.Connected -> listOf(Teal, Green)
        state is ConnectionState.KillSwitch -> listOf(Red, Orange)
        state.isBusy || state is ConnectionState.Recovering -> listOf(Orange, Color(0xFFD97706))
        else -> listOf(Cyan, Blue, DeepBlue)
    }
    val mainText = when {
        state is ConnectionState.Connected -> "DISCONNECT"
        state.isBusy -> "…"
        state is ConnectionState.KillSwitch || state is ConnectionState.Recovering -> "DISCONNECT"
        else -> "CONNECT"
    }
    Box(
        modifier = Modifier
            .size(168.dp)
            .shadow(24.dp, CircleShape)
            .clip(CircleShape)
            .background(Brush.radialGradient(colors))
            .border(3.dp, Cyan.copy(alpha = 0.8f), CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(mainText, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                stateLabel(state, fa),
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun StageStatus(strings: Strings, label: String, active: Boolean, done: Boolean) {
    val color = when {
        done -> Green
        active -> Orange
        else -> Color(0xFF64748B)
    }
    val status = when {
        done -> strings.connected
        active -> strings.connecting
        else -> strings.disconnected
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(" $label: $status", color = color, fontSize = 12.sp)
    }
}

// Logo is committed as base64 text in assets (snapshot pushes are UTF-8
// only) and decoded at runtime; no generated resources involved.
@Composable
private fun LogoImage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap = remember {
        runCatching {
            val b64 = context.assets.open("logo.webp.b64").bufferedReader().readText()
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "OnlyWolfVPN",
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(modifier = modifier.background(Brush.linearGradient(listOf(Cyan, Blue))))
    }
}


/** Output tab: engine selection (Xray/Psiphon/Tor/Aether/Proxy) + profiles. */
@Composable
private fun OutputScreen(
    palette: Palette,
    fa: Boolean,
    engine: String,
    onEngineChange: (String) -> Unit,
    profiles: List<Profile>,
    selectedId: String?,
    psiphonRegion: String,
    psiphonRegions: List<String>,
    onPsiphonRegionChange: (String) -> Unit,
    torRegion: String,
    onTorRegionChange: (String) -> Unit,
    onAddClick: () -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            if (fa) "خروجی" else "Output",
            color = palette.text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
        )
        SettingsCard(palette) {
            Column {
                Text(
                    if (fa) "موتور خروجی" else "Output engine",
                    color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "Xray", engine == "xray") { onEngineChange("xray") }
                    ChoiceChip(palette, "Psiphon", engine == "psiphon") { onEngineChange("psiphon") }
                    ChoiceChip(palette, "Tor", engine == "tor") { onEngineChange("tor") }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "Aether", engine == "aether") { onEngineChange("aether") }
                    ChoiceChip(palette, "Proxy", engine == "proxy") { onEngineChange("proxy") }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    when (engine) {
                        "psiphon" -> if (fa) "سایفون جای Xray؛ کانفیگ لازم نیست."
                            else "Psiphon instead of Xray; no config needed."
                        "tor" -> if (fa) "تور جای Xray؛ کانفیگ لازم نیست، کندتر است."
                            else "Tor instead of Xray; no config needed, slower."
                        "aether" -> if (fa) "فقط Aether؛ بدون Xray."
                            else "Aether only; no Xray."
                        "proxy" -> if (fa) "فقط پروکسی اول؛ در تب ورودی تنظیمش کن."
                            else "First-hop proxy only; configure it in Input."
                        else -> if (fa) "Xray از داخل هاپ اول به سرورت وصل می‌شود."
                            else "Xray connects to your server through the first hop."
                    },
                    color = palette.subText, fontSize = 12.sp,
                )
            }
        }
        SettingsCard(palette) {
            Column {
                Text(
                    if (fa) "کشور سایفون" else "Psiphon country",
                    color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (fa) "سریع‌ترین (خودکار) یا کشور خروجی مشخص. ✓ یعنی سایفون گفته این کشور موجود است."
                    else "Fastest (auto) or a specific egress country. ✓ = Psiphon reported it available.",
                    color = palette.subText, fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                val countries = listOf(
                    "" to if (fa) "سریع‌ترین (خودکار)" else "Fastest (auto)",
                    "AT" to "Austria", "BE" to "Belgium", "BG" to "Bulgaria",
                    "CA" to "Canada", "CH" to "Switzerland", "CZ" to "Czechia",
                    "DE" to "Germany", "DK" to "Denmark", "EE" to "Estonia",
                    "ES" to "Spain", "FI" to "Finland", "FR" to "France",
                    "GB" to "United Kingdom", "HU" to "Hungary", "IE" to "Ireland",
                    "IN" to "India", "IT" to "Italy", "JP" to "Japan",
                    "LV" to "Latvia", "NL" to "Netherlands", "NO" to "Norway",
                    "PL" to "Poland", "RO" to "Romania", "RS" to "Serbia",
                    "SE" to "Sweden", "SG" to "Singapore", "SK" to "Slovakia",
                    "UA" to "Ukraine", "US" to "United States",
                )
                countries.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (code, name) ->
                            ChoiceChip(
                                palette,
                                (if (code.isNotBlank() && code in psiphonRegions) "✓ " else "") +
                                    if (code.isBlank()) name else "$code $name",
                                psiphonRegion == code,
                            ) { onPsiphonRegionChange(code) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        SettingsCard(palette) {
            Column {
                Text(
                    if (fa) "کشور خروجی تور" else "Tor exit country",
                    color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (fa) "خودکار یا کشور مشخص (ExitNodes). کشور مشخص ممکن است اتصال را کندتر کند."
                    else "Auto or a specific exit country (ExitNodes). A specific country may be slower.",
                    color = palette.subText, fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                val torCountries = listOf(
                    "" to if (fa) "خودکار" else "Auto",
                    "de" to "Germany", "nl" to "Netherlands", "fr" to "France",
                    "gb" to "United Kingdom", "us" to "United States",
                    "ca" to "Canada", "ch" to "Switzerland", "se" to "Sweden",
                    "no" to "Norway", "fi" to "Finland", "at" to "Austria",
                    "be" to "Belgium", "es" to "Spain", "it" to "Italy",
                    "pl" to "Poland", "cz" to "Czechia", "ro" to "Romania",
                    "jp" to "Japan", "sg" to "Singapore", "au" to "Australia",
                )
                torCountries.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (code, name) ->
                            ChoiceChip(
                                palette,
                                if (code.isBlank()) name else "${code.uppercase()} $name",
                                torRegion == code,
                            ) { onTorRegionChange(code) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        SettingsCard(palette) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (fa) "پروفایل‌های Xray" else "Xray profiles",
                        color = palette.text, fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        modifier = Modifier.size(36.dp).clip(CircleShape)
                            .background(Brush.linearGradient(listOf(Cyan, Blue)))
                            .clickable { onAddClick() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("+", color = Color.White, fontSize = 22.sp,
                            fontWeight = FontWeight.Bold)
                    }
                }
                if (profiles.isEmpty()) {
                    Text(
                        if (fa) "پروفایلی نیست؛ با + کانفیگ اضافه کن."
                        else "No profiles yet; add a config with +.",
                        color = palette.subText, fontSize = 13.sp,
                    )
                }
                profiles.forEach { profile ->
                    val selected = profile.id == selectedId
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) palette.cardSelected else palette.chipBg)
                            .clickable { onSelect(profile.id) }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (selected) "✓" else "○",
                            color = if (selected) Cyan else palette.subText,
                            fontSize = 18.sp,
                            modifier = Modifier.padding(horizontal = 6.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.name, color = palette.text, fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.Bold
                                    else FontWeight.Normal)
                            Text(profile.protocol.uppercase(), color = Cyan, fontSize = 11.sp)
                        }
                        Button(
                            onClick = { onDelete(profile.id) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Red.copy(alpha = 0.85f),
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(if (fa) "حذف" else "Delete", fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    section: String,
    palette: Palette,
    strings: Strings,
    dark: Boolean,
    fa: Boolean,
    onDarkChange: (Boolean) -> Unit,
    onFaChange: (Boolean) -> Unit,
    aetherProtocol: String,
    onProtocolChange: (String) -> Unit,
    aetherScan: String,
    onScanChange: (String) -> Unit,
    aetherFallback: Boolean,
    onFallbackChange: (Boolean) -> Unit,
    aetherSni: String,
    onSniChange: (String) -> Unit,
    aetherTransport: String,
    onTransportChange: (String) -> Unit,
    aetherFragment: Boolean,
    onFragmentChange: (Boolean) -> Unit,
    proxyEnabled: Boolean,
    onProxyEnabledChange: (Boolean) -> Unit,
    proxyType: String,
    onProxyTypeChange: (String) -> Unit,
    proxyHost: String,
    onProxyHostChange: (String) -> Unit,
    proxyPort: String,
    onProxyPortChange: (String) -> Unit,
    proxyUser: String,
    onProxyUserChange: (String) -> Unit,
    proxyPass: String,
    onProxyPassChange: (String) -> Unit,
    proxyTls: Boolean,
    onProxyTlsChange: (Boolean) -> Unit,
    proxyInsecure: Boolean,
    onProxyInsecureChange: (Boolean) -> Unit,
    proxySni: String,
    onProxySniChange: (String) -> Unit,
    proxySocksVersion: String,
    onProxySocksVersionChange: (String) -> Unit,
    peerMasque: String,
    onPeerMasqueChange: (String) -> Unit,
    peerWg: String,
    onPeerWgChange: (String) -> Unit,
    bestEndpoint: String,
    bestProtocol: String,
    endpointScan: ir.onlywolf.vpn.service.EndpointScanState,
    onFindBest: (String) -> Unit,
    onCancelFindBest: () -> Unit,
    onUseBest: () -> Unit,
    splitTunnel: Boolean,
    onSplitTunnelChange: (Boolean) -> Unit,
    splitApps: Set<String>,
    onSplitAppsChange: (Set<String>) -> Unit,
) {
    val context = LocalContext.current
    val appVersion = remember {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION") info.versionCode.toLong()
            }
            "${info.versionName} ($code)"
        }.getOrDefault("?")
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LogoImage(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, Cyan.copy(alpha = 0.7f), RoundedCornerShape(12.dp)),
            )
            Text(
                when (section) {
                    "input" -> if (fa) "ورودی" else "Input"
                    else -> strings.settingsTab
                },
                color = palette.text,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 12.dp),
            )
        }

        if (section == "settings") {
        SettingsCard(palette) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(strings.theme, color = palette.text, fontSize = 16.sp,
                        fontWeight = FontWeight.Bold)
                    Text(
                        if (dark) strings.dark else strings.light,
                        color = palette.subText,
                        fontSize = 13.sp,
                    )
                }
                Text(strings.light, color = palette.subText, fontSize = 13.sp)
                Switch(
                    checked = dark,
                    onCheckedChange = onDarkChange,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
                Text(strings.dark, color = palette.subText, fontSize = 13.sp)
            }
        }
        }

        if (section == "settings") {
        SettingsCard(palette) {
            Column {
                Text(strings.language, color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "فارسی", fa) { onFaChange(true) }
                    ChoiceChip(palette, "English", !fa) { onFaChange(false) }
                }
            }
        }
        }

        if (section == "input") {
        SettingsCard(palette) {
            Column {
                Text(strings.aetherProtocol, color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "Auto (خودکار)", aetherProtocol == "auto") { onProtocolChange("auto") }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "MASQUE", aetherProtocol == "masque") { onProtocolChange("masque") }
                    ChoiceChip(palette, "WireGuard", aetherProtocol == "wg") { onProtocolChange("wg") }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "WireGuard over MASQUE (Gool)", aetherProtocol == "gool") { onProtocolChange("gool") }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "WireGuard in WireGuard (Gool Classic)", aetherProtocol == "gool-classic") { onProtocolChange("gool-classic") }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        strings.autoFallback,
                        color = palette.text,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = aetherFallback, onCheckedChange = onFallbackChange)
                }
                Text(strings.fallbackHint, color = palette.subText, fontSize = 12.sp)
            }
        }
        }


        if (section == "input") {
        SettingsCard(palette) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (fa) "پروکسی اول (هاپ اول)" else "First-hop proxy",
                            color = palette.text, fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            if (fa) "اول پروکسی وصل می‌شود، بعد سایفون/تور/Xray از داخل آن. خاموش = اول Aether."
                            else "Proxy connects first, then Psiphon/Tor/Xray through it. Off = Aether first.",
                            color = palette.subText, fontSize = 12.sp,
                        )
                    }
                    Switch(checked = proxyEnabled, onCheckedChange = onProxyEnabledChange)
                }
                if (proxyEnabled) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChoiceChip(palette, "SOCKS5", proxyType == "socks5") { onProxyTypeChange("socks5") }
                        ChoiceChip(palette, "HTTP", proxyType == "http") { onProxyTypeChange("http") }
                        ChoiceChip(palette, "HTTPS", proxyType == "https") { onProxyTypeChange("https") }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = proxyHost,
                            onValueChange = { onProxyHostChange(it.filter { c -> !c.isWhitespace() }) },
                            placeholder = { Text("1.2.3.4") },
                            label = { Text(if (fa) "هاست پروکسی" else "Proxy host") },
                            singleLine = true,
                            modifier = Modifier.weight(2f),
                        )
                        OutlinedTextField(
                            value = proxyPort,
                            onValueChange = { onProxyPortChange(it.filter { c -> c.isDigit() }) },
                            placeholder = { Text("1080") },
                            label = { Text(if (fa) "پورت" else "Port") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = proxyUser,
                            onValueChange = { onProxyUserChange(it.filter { c -> !c.isWhitespace() }) },
                            label = { Text(if (fa) "نام کاربری (اختیاری)" else "Username (optional)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = proxyPass,
                            onValueChange = onProxyPassChange,
                            label = { Text(if (fa) "رمز (اختیاری)" else "Password (optional)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (proxyType == "socks5") {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (fa) "نسخه SOCKS" else "SOCKS version",
                            color = palette.text, fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ChoiceChip(palette, "SOCKS4", proxySocksVersion == "4") { onProxySocksVersionChange("4") }
                            ChoiceChip(palette, "SOCKS4a", proxySocksVersion == "4a") { onProxySocksVersionChange("4a") }
                            ChoiceChip(palette, "SOCKS5", proxySocksVersion == "5") { onProxySocksVersionChange("5") }
                        }
                    } else {
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (fa) "TLS (HTTPS)" else "TLS (HTTPS)",
                                color = palette.text, fontSize = 14.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = proxyType == "https" || proxyTls,
                                onCheckedChange = {
                                    onProxyTlsChange(it)
                                    onProxyTypeChange(if (it) "https" else "http")
                                },
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (fa) "Insecure (بدون بررسی گواهی)" else "Insecure (skip cert verify)",
                                color = palette.text, fontSize = 14.sp,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(checked = proxyInsecure, onCheckedChange = onProxyInsecureChange)
                        }
                        OutlinedTextField(
                            value = proxySni,
                            onValueChange = { onProxySniChange(it.filter { c -> !c.isWhitespace() }) },
                            placeholder = { Text(if (fa) "مثل www.google.com" else "e.g. www.google.com") },
                            label = { Text("TLS SNI") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
        }

        if (section == "input") {
        SettingsCard(palette) {
            Column {
                Text(strings.aetherSni, color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                val sniValid = aetherSni.isBlank() || Regex(
                    "^[a-zA-Z0-9]([a-zA-Z0-9-]*[a-zA-Z0-9])?(\\.[a-zA-Z0-9]([a-zA-Z0-9-]*[a-zA-Z0-9])?)+$"
                ).matches(aetherSni.trim())
                OutlinedTextField(
                    value = aetherSni,
                    onValueChange = { onSniChange(it.filter { c -> !c.isWhitespace() }) },
                    placeholder = { Text("www.cloudflare.com") },
                    singleLine = true,
                    isError = !sniValid,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (sniValid) strings.sniHint else strings.sniInvalid,
                    color = if (sniValid) palette.subText else Red,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
        }

        if (section == "input") {
        SettingsCard(palette) {
            Column {
                Text(strings.masqueTransport, color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "Nothing", aetherTransport == "none") { onTransportChange("none") }
                    ChoiceChip(palette, "HTTP/3 (H3)", aetherTransport == "h3") { onTransportChange("h3") }
                    ChoiceChip(palette, "HTTP/2 (H2)", aetherTransport == "h2") { onTransportChange("h2") }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        strings.fragment,
                        color = palette.text,
                        fontSize = 15.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = aetherFragment,
                        onCheckedChange = onFragmentChange,
                    )
                }
                Text(strings.transportHint, color = palette.subText, fontSize = 12.sp)
            }
        }
        }

        if (section == "input") {
        SettingsCard(palette) {
            Column {
                Text(strings.scanMode, color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "turbo", aetherScan == "turbo") { onScanChange("turbo") }
                    ChoiceChip(palette, "balanced", aetherScan == "balanced") { onScanChange("balanced") }
                    ChoiceChip(palette, "thorough", aetherScan == "thorough") { onScanChange("thorough") }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, "stealth", aetherScan == "stealth") { onScanChange("stealth") }
                    ChoiceChip(palette, "ironclad", aetherScan == "ironclad") { onScanChange("ironclad") }
                }
            }
        }
        }


        if (section == "input") {
        SettingsCard(palette) {
            Column {
                Text(strings.endpointTitle, color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(strings.endpointHint, color = palette.subText, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                val peerRegex = Regex("^\\d{1,3}(\\.\\d{1,3}){3}:\\d{1,5}$")
                OutlinedTextField(
                    value = peerMasque,
                    onValueChange = { onPeerMasqueChange(it.filter { c -> !c.isWhitespace() }) },
                    label = { Text(strings.masqueEndpoint) },
                    placeholder = { Text("162.159.199.1:443") },
                    singleLine = true,
                    isError = peerMasque.isNotBlank() && !peerRegex.matches(peerMasque.trim()),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = peerWg,
                    onValueChange = { onPeerWgChange(it.filter { c -> !c.isWhitespace() }) },
                    label = { Text(strings.wgEndpoint) },
                    placeholder = { Text("162.159.192.1:2408") },
                    singleLine = true,
                    isError = peerWg.isNotBlank() && !peerRegex.matches(peerWg.trim()),
                    modifier = Modifier.fillMaxWidth(),
                )
                if ((peerMasque.isNotBlank() && !peerRegex.matches(peerMasque.trim())) ||
                    (peerWg.isNotBlank() && !peerRegex.matches(peerWg.trim()))) {
                    Text(strings.endpointInvalid, color = Red, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp))
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { onFindBest("masque") },
                    enabled = !endpointScan.running,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.findBestMasque)
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { onFindBest("wg") },
                    enabled = !endpointScan.running,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.findBestWg)
                }
                Text(strings.findBestHint, color = palette.subText, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp))
                if (endpointScan.message.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (endpointScan.running) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Cyan,
                            )
                            Spacer(Modifier.size(8.dp))
                        }
                        Text(
                            endpointScan.message,
                            color = if (endpointScan.endpoint.isNotBlank()) Green
                            else palette.text,
                            fontSize = 13.sp,
                        )
                    }
                }
                if (endpointScan.running) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onCancelFindBest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(strings.cancel)
                    }
                }
                if (bestEndpoint.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "${strings.bestEndpoint}: $bestEndpoint" +
                            if (bestProtocol.isNotBlank()) " ($bestProtocol)" else "",
                        color = palette.text, fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = onUseBest, modifier = Modifier.fillMaxWidth()) {
                        Text(strings.useBest)
                    }
                }
            }
        }
        }

        if (section == "settings") {
        SettingsCard(palette) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        strings.splitTunnel,
                        color = palette.text,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = splitTunnel, onCheckedChange = onSplitTunnelChange)
                }
                Text(strings.splitHint, color = palette.subText, fontSize = 12.sp)
                if (splitTunnel) {
                    Spacer(Modifier.height(8.dp))
                    Text(strings.splitReconnect, color = palette.subText, fontSize = 12.sp)
                    if (splitApps.isEmpty()) {
                        Text(strings.splitNone, color = Orange, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    var query by remember { mutableStateOf("") }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(strings.splitSearch) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val apps = remember {
                        val pm = context.packageManager
                        val intent = Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_LAUNCHER)
                        pm.queryIntentActivities(intent, 0)
                            .map { it.activityInfo.packageName }
                            .distinct()
                            .filter { it != context.packageName }
                            .mapNotNull { pkg ->
                                runCatching {
                                    val info = pm.getApplicationInfo(pkg, 0)
                                    Triple(pkg, pm.getApplicationLabel(info).toString(), info)
                                }.getOrNull()
                            }
                            .sortedBy { it.second.lowercase() }
                    }
                    val filtered = apps.filter {
                        query.isBlank() || it.second.contains(query, true) ||
                            it.first.contains(query, true)
                    }
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(filtered, key = { it.first }) { (pkg, label, info) ->
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable {
                                        onSplitAppsChange(
                                            if (pkg in splitApps) splitApps - pkg
                                            else splitApps + pkg
                                        )
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val icon = remember(pkg) {
                                    runCatching {
                                        val d = context.packageManager.getApplicationIcon(info)
                                        val bmp = android.graphics.Bitmap.createBitmap(
                                            96, 96, android.graphics.Bitmap.Config.ARGB_8888
                                        )
                                        val canvas = android.graphics.Canvas(bmp)
                                        d.setBounds(0, 0, 96, 96)
                                        d.draw(canvas)
                                        bmp.asImageBitmap()
                                    }.getOrNull()
                                }
                                if (icon != null) {
                                    Image(icon, contentDescription = null,
                                        modifier = Modifier.size(36.dp))
                                }
                                Column(modifier = Modifier.weight(1f)
                                    .padding(horizontal = 10.dp)) {
                                    Text(label, color = palette.text, fontSize = 14.sp)
                                    Text(pkg, color = palette.subText, fontSize = 11.sp)
                                }
                                Checkbox(
                                    checked = pkg in splitApps,
                                    onCheckedChange = { checked ->
                                        onSplitAppsChange(
                                            if (checked) splitApps + pkg else splitApps - pkg
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        }

        if (section == "settings") {
        SettingsCard(palette) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(strings.versions, color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                VersionRow(palette, strings.appVersion, appVersion)
                VersionRow(palette, strings.aetherVersion, AETHER_VERSION)
                VersionRow(palette, strings.xrayVersion, XRAY_VERSION)
                VersionRow(palette, strings.hevVersion, HEV_COMMIT)
            }
        }
        }
    }
}

@Composable
private fun SettingsCard(palette: Palette, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = palette.card),
    ) {
        Box(modifier = Modifier.padding(16.dp)) { content() }
    }
}

@Composable
private fun ChoiceChip(
    palette: Palette,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) Brush.linearGradient(listOf(Cyan, Blue))
                else Brush.linearGradient(listOf(palette.chipBg, palette.chipBg))
            )
            .clickable { onClick() }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) Color.White else palette.subText,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

@Composable
private fun VersionRow(palette: Palette, label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(label, color = palette.subText, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, color = Cyan, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AddProfileDialog(
    palette: Palette,
    strings: Strings,
    fa: Boolean,
    onDismiss: () -> Unit,
    onAdd: (String) -> Result<Unit>,
) {
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.card,
        title = {
            Text(strings.addConfig, color = palette.text, fontWeight = FontWeight.Bold)
        },
        text = {
            Column {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text(strings.configLabel) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 5,
                )
                error?.let {
                    Text(it, color = Red, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp))
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val result = onAdd(input.trim())
                    if (result.isFailure) {
                        error = if (fa) {
                            "کانفیگ معتبر نیست: ${result.exceptionOrNull()?.message}"
                        } else {
                            "Invalid config: ${result.exceptionOrNull()?.message}"
                        }
                    }
                },
                enabled = input.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Blue,
                    contentColor = Color.White,
                ),
            ) { Text(strings.add) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancel, color = Cyan) }
        },
    )
}

@Composable
private fun LogsScreen(palette: Palette, strings: Strings, fa: Boolean) {
    val lines by LogBus.lines.collectAsState()
    var filter by remember { mutableStateOf<LogSource?>(null) }
    val shown = if (filter == null) lines else lines.filter { it.source == filter }
    val listState = rememberLazyListState()
    LaunchedEffect(shown.size) {
        if (shown.isNotEmpty()) listState.animateScrollToItem(shown.lastIndex)
    }
    fun sourceLabel(source: LogSource): String =
        if (source == LogSource.SYSTEM) strings.system else source.label
    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                strings.logs,
                color = palette.text,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { LogBus.clear() }) {
                Text(strings.clear, color = Cyan, maxLines = 1, softWrap = false)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            FilterChip(
                selected = filter == null,
                onClick = { filter = null },
                label = { Text(strings.all) },
                colors = FilterChipDefaults.filterChipColors(
                    labelColor = palette.text,
                    selectedContainerColor = Blue,
                    selectedLabelColor = Color.White,
                ),
            )
            LogSource.entries.forEach { source ->
                FilterChip(
                    selected = filter == source,
                    onClick = { filter = source },
                    label = { Text(sourceLabel(source), maxLines = 1, softWrap = false) },
                    colors = FilterChipDefaults.filterChipColors(
                        labelColor = palette.text,
                        selectedContainerColor = Blue,
                        selectedLabelColor = Color.White,
                    ),
                )
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            items(shown) { line ->
                Text(
                    "${line.time} [${sourceLabel(line.source)}] ${line.text}",
                    color = palette.text,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                )
            }
        }
    }
}

/**
 * TCP-connect ping to the profile's Xray server (host:port from its outbound
 * JSON). Returns elapsed ms, or -1 when unreachable / timed out. The app is
 * excluded from its own TUN, so this measures the direct path to the server.
 */
private suspend fun tcpPingMs(profile: Profile): Long = withContext(Dispatchers.IO) {
    val hostPort = runCatching {
        val settings = JSONObject(profile.outboundJson).getJSONObject("settings")
        val server = when {
            settings.has("vnext") -> settings.getJSONArray("vnext").getJSONObject(0)
            settings.has("servers") -> settings.getJSONArray("servers").getJSONObject(0)
            else -> null
        }
        if (server == null) null
        else server.getString("address") to server.getInt("port")
    }.getOrNull() ?: return@withContext -1L
    val started = System.nanoTime()
    runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(hostPort.first, hostPort.second), 3000)
        }
        (System.nanoTime() - started) / 1_000_000
    }.getOrDefault(-1L)
}
