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
import android.os.PowerManager
import android.provider.Settings
import android.net.Uri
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
    // Input defaults to Auto on fresh install and once on upgrade:
    // connection mode Auto must be preselected, not blank. Later
    // manual choices persist (migration flag prevents re-forcing).
    remember {
        if (!prefs.getBoolean("aether_auto_default_v2", false)) {
            prefs.edit()
                .putString("aether_protocol", "auto")
                .putString("aether_transport", "auto")
                .putString("aether_scan", "auto")
                .putString("aether_sni", "")
                .putString("aether_opener", "auto")
                .putString("aether_nat64", "auto")
                .putBoolean("aether_fragment", false)
                .putBoolean("aether_fallback", true)
                .putBoolean("aether_endpoint_auto", true)
                .putBoolean("aether_auto_default_v2", true).apply()
        }
        true
    }
    var aetherProtocol by remember {
        mutableStateOf(prefs.getString("aether_protocol", "auto") ?: "auto")
    }
    var aetherScan by remember { mutableStateOf(prefs.getString("aether_scan", "auto") ?: "auto") }
    var aetherFallback by remember { mutableStateOf(prefs.getBoolean("aether_fallback", true)) }
    var aetherSni by remember { mutableStateOf(prefs.getString("aether_sni", "") ?: "") }
    var aetherTransport by remember { mutableStateOf(prefs.getString("aether_transport", "auto") ?: "auto") }
    // Fragmentation is OFF by default until Omid turns it on
    // (toggle, or a mode that needs it: Anti-DPI/WireGuard/Gool).
    // One-time reset: earlier builds defaulted it on.
    remember {
        if (!prefs.getBoolean("aether_fragment_default_off_v1", false)) {
            prefs.edit().putBoolean("aether_fragment", false)
                .putBoolean("aether_fragment_default_off_v1", true).apply()
        }
        true
    }
    var aetherFragment by remember { mutableStateOf(prefs.getBoolean("aether_fragment", false)) }
    var aetherOpener by remember { mutableStateOf(prefs.getString("aether_opener", "auto") ?: "auto") }
    var aetherNat64 by remember { mutableStateOf(prefs.getString("aether_nat64", "auto") ?: "auto") }
    var engine by remember {
        // Output is only Xray/Psiphon/Tor; migrate old aether/proxy engines.
        val saved = prefs.getString("engine", "xray") ?: "xray"
        mutableStateOf(if (saved in listOf("xray", "psiphon", "tor", "wireguard")) saved else "xray")
    }
    var proxyEnabled by remember { mutableStateOf(prefs.getBoolean("proxy_enabled", false)) }
    var proxyType by remember { mutableStateOf(prefs.getString("proxy_type", "socks5") ?: "socks5") }
    // Left oval = active input: aether / http / socks. Values live in Input tab.
    var inputMode by remember {
        val saved = prefs.getString("input_mode", null)
        mutableStateOf(saved?.takeIf { it in listOf("aether", "http", "socks") }
            ?: if (!proxyEnabled) "aether" else if (proxyType == "socks5") "socks" else "http")
    }
    fun applyInputMode(mode: String) {
        inputMode = mode
        proxyEnabled = mode != "aether"
        if (mode == "http" && proxyType == "socks5") proxyType = "http"
        if (mode == "socks") proxyType = "socks5"
        prefs.edit().putString("input_mode", mode)
            .putBoolean("proxy_enabled", proxyEnabled)
            .putString("proxy_type", proxyType).apply()
    }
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
    var torBridge by remember { mutableStateOf(prefs.getString("tor_bridge", "none") ?: "none") }
    var torWebTunnelBridges by remember {
        mutableStateOf(prefs.getString("tor_webtunnel_bridges", "") ?: "") }
    val psiphonRegions = remember {
        (prefs.getString("psiphon_regions", "") ?: "").split(",").filter { it.isNotBlank() }
    }
    var endpointAuto by remember {
        mutableStateOf(prefs.getBoolean("aether_endpoint_auto", true)) }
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
    // Whole scan state as key: even if auto finds the same MASQUE
    // endpoint as last time, the visible MASQUE field refreshes.
    LaunchedEffect(endpointScan) {
        if (endpointScan.endpoint.isNotBlank()) {
            if (endpointScan.protocol == "wg") peerWg = endpointScan.endpoint
            else peerMasque = endpointScan.endpoint
            bestEndpoint = endpointScan.endpoint
            bestProtocol = endpointScan.protocol
        }
    }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(tab) {
        if (tab == 1) {
            peerMasque = prefs.getString("aether_peer_masque", "") ?: ""
            peerWg = prefs.getString("aether_peer_wg", "") ?: ""
        }
    }
    var showAddDialog by remember { mutableStateOf(false) }

    fun startVpn(profile: Profile?) {
        // Ask once for battery-optimization exemption so Doze / Xiaomi
        // battery saver cannot kill the tunnel when the screen is off.
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(context.packageName)) {
                context.startActivity(Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + context.packageName)))
            }
        }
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
                                inputMode = inputMode,
                                onInputModeChange = { applyInputMode(it) },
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
                                torBridge = torBridge,
                                torWebTunnelBridges = torWebTunnelBridges,
                                onTorWebTunnelBridgesChange = {
                                    torWebTunnelBridges = it
                                    prefs.edit().putString("tor_webtunnel_bridges", it).apply()
                                },
                                onTorBridgeChange = {
                                    torBridge = it
                                    prefs.edit().putString("tor_bridge", it).apply()
                                },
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
                                aetherOpener = aetherOpener,
                                onOpenerChange = {
                                    aetherOpener = it
                                    prefs.edit().putString("aether_opener", it).apply()
                                },
                                aetherNat64 = aetherNat64,
                                onNat64Change = {
                                    aetherNat64 = it
                                    prefs.edit().putString("aether_nat64", it).apply()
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
                                onProxyEnabledChange = {
                                    applyInputMode(
                                        if (!it) "aether"
                                        else if (proxyType == "socks5") "socks" else "http")
                                },
                                proxyType = proxyType,
                                onProxyTypeChange = {
                                    proxyType = it
                                    prefs.edit().putString("proxy_type", it).apply()
                                    applyInputMode(if (it == "socks5") "socks" else "http")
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
                                endpointAuto = endpointAuto,
                                onEndpointAutoChange = {
                                    endpointAuto = it
                                    prefs.edit().putBoolean("aether_endpoint_auto", it).apply()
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
            onAdd = { text ->
                val bulk = ProfileParser.parseMany(text)
                val existing = profiles.map { it.link }.toSet()
                val fresh = bulk.profiles.filter { it.link !in existing }
                val dup = bulk.duplicates + (bulk.profiles.size - fresh.size)
                if (fresh.isEmpty()) {
                    val msg = when {
                        bulk.errors.isNotEmpty() -> bulk.errors.joinToString("\n")
                        dup > 0 -> if (fa) "همه تکراری بودن ($dup)" else "All duplicates ($dup)"
                        else -> if (fa) "کانفیگی اضافه نشد" else "Nothing added"
                    }
                    Result.failure(IllegalArgumentException(msg))
                } else {
                    scope.launch {
                        store.saveAll(profiles + fresh)
                        store.select(fresh.first().id)
                    }
                    val summary = if (fa) {
                        "${fresh.size} کانفیگ اضافه شد" +
                            (if (dup > 0) "، $dup تکراری رد شد" else "") +
                            (if (bulk.errors.isNotEmpty())
                                "، ${bulk.errors.size} خطا:\n" + bulk.errors.joinToString("\n") else "")
                    } else {
                        "Added ${fresh.size} config(s)" +
                            (if (dup > 0) ", $dup duplicate(s) skipped" else "") +
                            (if (bulk.errors.isNotEmpty())
                                ", ${bulk.errors.size} error(s):\n" + bulk.errors.joinToString("\n") else "")
                    }
                    if (bulk.errors.isEmpty()) showAddDialog = false
                    Result.success(summary)
                }
            },
        )
    }
}

/** Bottom tabs LTR: Connection, Input, Output, Logs, Settings. */
