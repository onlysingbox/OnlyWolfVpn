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
val Cyan = Color(0xFF22D3EE)
val Blue = Color(0xFF2563EB)
val DeepBlue = Color(0xFF1E3A8A)
val Green = Color(0xFF22C55E)
val Teal = Color(0xFF14B8A6)
val Orange = Color(0xFFF59E0B)
val Red = Color(0xFFEF4444)

// Pinned core versions (kept in sync with .github/workflows/build.yml).
const val AETHER_VERSION = "v2.5.0"
const val XRAY_VERSION = "v26.11.9"
const val HEV_COMMIT = "b6a06542"

data class Palette(
    val bg: List<Color>,
    val card: Color,
    val cardSelected: Color,
    val text: Color,
    val subText: Color,
    val chipBg: Color,
    val barBg: Color,
)

val DarkPalette = Palette(
    bg = listOf(Color(0xFF020617), Color(0xFF082F6B), Color(0xFF0B1E4B), Color(0xFF020617)),
    card = Color(0xFF0F2A5C),
    cardSelected = Color(0xFF155E9C),
    text = Color.White,
    subText = Color(0xFFBFDBFE),
    chipBg = Color(0xFF020617).copy(alpha = 0.55f),
    barBg = Color(0xFF071633),
)

val LightPalette = Palette(
    bg = listOf(Color(0xFFE0F2FE), Color(0xFFBAE6FD), Color(0xFFEFF6FF), Color(0xFFDBEAFE)),
    card = Color.White,
    cardSelected = Color(0xFFBFDBFE),
    text = Color(0xFF0B1E4B),
    subText = Color(0xFF33507A),
    chipBg = Color.White.copy(alpha = 0.8f),
    barBg = Color(0xFFDBEAFE),
)

data class Strings(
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

val FaStrings = Strings(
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
    fragment = "فرگمنت TLS (پیش‌فرض خاموش؛ فقط ضد فیلتر، Gool و WireGuard روشنش می‌کنن)",
    splitTunnel = "اسپلیت تونل (فقط اپ‌های انتخابی)",
    splitHint = "فقط اپ‌هایی که تیک می‌زنی از فیلترشکن عبور می‌کنن؛ بقیه با اینترنت عادی و بدون فیلترشکن کار می‌کنن",
    splitSearch = "جستجوی اپ…",
    splitNone = "هیچ اپی انتخاب نشده؛ همه اپ‌ها از فیلترشکن عبور می‌کنن",
    splitReconnect = "تغییر انتخاب‌ها بعد از قطع و وصل دوباره اعمال می‌شه",
    endpointTitle = "اندپوینت Aether (Find Best Endpoint)",
    endpointHint = "خالی = Aether خودش اسکن می‌کنه. اندپوینت ثابت به شکل ip:port بنویس، مثلاً 162.159.199.1:443 برای MASQUE و 162.159.192.1:2408 برای WireGuard",
    masqueEndpoint = "اندپوینت MASQUE (ip:port)",
    wgEndpoint = "اندپوینت WireGuard (ip:port)",
    findBest = "⚡ اندپوینت خودکار — بهترین را پیدا کن",
    findBestMasque = "Find Best Endpoint برای MASQUE",
    findBestWg = "Find Best Endpoint برای WireGuard",
    findBestHint = "دکمه خودکار اول MASQUE بعد WireGuard را اسکن می‌کند و بهترین اندپوینت را خودش در فیلد می‌نویسد و ذخیره می‌کند؛ دکمه‌های جدا هم برای هر پروتکل هستند",
    bestEndpoint = "بهترین اندپوینت پیدا‌شده",
    useBest = "ثابت کردن این اندپوینت",
    endpointInvalid = "فرمت درست ip:port هست",
)

val EnStrings = Strings(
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
    fragment = "TLS fragmentation (off by default; only Anti-DPI, Gool and WireGuard turn it on)",
    splitTunnel = "Split tunnel (selected apps only)",
    splitHint = "Only checked apps go through the VPN; other apps use direct internet normally",
    splitSearch = "Search apps…",
    splitNone = "No apps selected; all apps will go through the VPN",
    splitReconnect = "Selection changes apply after reconnecting",
    endpointTitle = "Aether endpoint (Find Best Endpoint)",
    endpointHint = "Empty = Aether scans itself. Fixed endpoint as ip:port, e.g. 162.159.199.1:443 for MASQUE, 162.159.192.1:2408 for WireGuard",
    masqueEndpoint = "MASQUE endpoint (ip:port)",
    wgEndpoint = "WireGuard endpoint (ip:port)",
    findBest = "⚡ Auto endpoint — find the best",
    findBestMasque = "Find Best Endpoint (MASQUE)",
    findBestWg = "Find Best Endpoint (WireGuard)",
    findBestHint = "The auto button scans MASQUE then WireGuard and fills+saves the best endpoint itself; separate per-protocol buttons remain below",
    bestEndpoint = "Best endpoint found",
    useBest = "Pin this endpoint",
    endpointInvalid = "Use ip:port format",
)

fun stateLabel(state: ConnectionState, fa: Boolean): String = when (state) {
    ConnectionState.Idle -> if (fa) "قطع" else "Disconnected"
    ConnectionState.StartingAether -> if (fa) "در حال اتصال Aether…" else "Connecting Aether…"
    ConnectionState.StartingXray -> if (fa) "در حال اتصال Xray…" else "Connecting Xray…"
    ConnectionState.StartingPsiphon -> if (fa) "در حال اتصال سایفون…" else "Connecting Psiphon…"
    ConnectionState.StartingTor -> if (fa) "در حال اتصال تور…" else "Connecting Tor…"
    ConnectionState.StartingWireGuard -> if (fa) "در حال اتصال وایرگارد…" else "Connecting WireGuard…"
    ConnectionState.StartingOpenVpn -> if (fa) "در حال اتصال OpenVPN…" else "Connecting OpenVPN…"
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

