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
