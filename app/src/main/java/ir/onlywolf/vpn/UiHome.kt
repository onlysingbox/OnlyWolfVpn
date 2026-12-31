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
import androidx.compose.foundation.layout.width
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
@Composable
fun BottomBar(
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

        Spacer(Modifier.height(10.dp))
        // Boxes 2/3 + 3/3: OpenVPN and WireGuard uploaded files.
        // Bounded height, internal scroll, safe bottom padding so
        // nothing sits under the phone navigation keys.
        val homePrefs = LocalContext.current.getSharedPreferences(
            "settings", android.content.Context.MODE_PRIVATE)
        EngineFileBox(
            palette, fa, title = "OpenVPN",
            fileName = homePrefs.getString("ovpn_name", "") ?: "",
            selected = engine == "openvpn",
            onClick = { onEngineChange("openvpn") },
        )
        Spacer(Modifier.height(8.dp))
        EngineFileBox(
            palette, fa, title = "WireGuard",
            fileName = homePrefs.getString("wg_name", "") ?: "",
            selected = engine == "wireguard",
            onClick = { onEngineChange("wireguard") },
        )
        Spacer(Modifier.height(14.dp).navigationBarsPadding())
    }
}

@Composable
fun HomeScreen(
    palette: Palette,
    strings: Strings,
    fa: Boolean,
    state: ConnectionState,
    profiles: List<Profile>,
    selectedId: String?,
    engine: String,
    onEngineChange: (String) -> Unit,
    inputMode: String,
    onInputModeChange: (String) -> Unit,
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

        // Vertical oval selectors beside the connect circle.
        // Left = active input (Aether / HTTP / SOCKS; values in Input tab,
        // Aether protocol settings also there). Right = output engine
        // (Xray / Psiphon / Tor only). Forced LTR.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OvalSelector(
                    palette = palette,
                    options = listOf(
                        OvalOption("aether", "⬢", "Aether"),
                        OvalOption("http", "⇄", "HTTP"),
                        OvalOption("socks", "⇥", "SOCKS"),
                    ),
                    selected = inputMode,
                    enabled = !state.isBusy && !state.isUp,
                    onSelect = onInputModeChange,
                )
                ConnectButton(state = state, fa = fa, onClick = onConnectClick)
                OvalSelector(
                    palette = palette,
                    options = listOf(
                        OvalOption("xray", "✕", "Xray"),
                        OvalOption("psiphon", "Ψ", "Psiphon"),
                        OvalOption("tor", "🧅", "Tor"),
                        OvalOption("wireguard", "🛡", "WireGuard"),
                        OvalOption("openvpn", "🔐", "OpenVPN"),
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
            state is ConnectionState.StartingTor ||
            state is ConnectionState.StartingWireGuard ||
            state is ConnectionState.StartingOpenVpn
        val firstDone = engineActive || state is ConnectionState.StartingTun || state.isUp
        val engineDone = state is ConnectionState.StartingTun || state.isUp
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            StageStatus(strings, when (inputMode) { "http" -> "HTTP"; "socks" -> "SOCKS"; else -> "Aether" },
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

        // Box 1/3: Xray — main page shows ONLY the checked/selected
        // server; adding/selecting servers happens in Output tab.
        val selectedProfile = profiles.firstOrNull { it.id == selectedId }
        EngineFileBox(
            palette, fa, title = "Xray",
            fileName = selectedProfile?.let {
                it.name + " (" + it.protocol.uppercase() + ")"
            } ?: "",
            selected = engine == "xray",
            onClick = { onEngineChange("xray") },
        )

        Spacer(Modifier.height(10.dp))
        // Boxes 2/3 + 3/3: OpenVPN and WireGuard uploaded files.
        // Bounded height, internal scroll, safe bottom padding so
        // nothing sits under the phone navigation keys.
        val homePrefs = LocalContext.current.getSharedPreferences(
            "settings", android.content.Context.MODE_PRIVATE)
        EngineFileBox(
            palette, fa, title = "OpenVPN",
            fileName = homePrefs.getString("ovpn_name", "") ?: "",
            selected = engine == "openvpn",
            onClick = { onEngineChange("openvpn") },
        )
        Spacer(Modifier.height(8.dp))
        EngineFileBox(
            palette, fa, title = "WireGuard",
            fileName = homePrefs.getString("wg_name", "") ?: "",
            selected = engine == "wireguard",
            onClick = { onEngineChange("wireguard") },
        )
        Spacer(Modifier.height(14.dp).navigationBarsPadding())
    }
}

@Composable
fun HomeScreen(
    palette: Palette,
    strings: Strings,
    fa: Boolean,
    state: ConnectionState,
    profiles: List<Profile>,
    selectedId: String?,
    engine: String,
    onEngineChange: (String) -> Unit,
    inputMode: String,
    onInputModeChange: (String) -> Unit,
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

        // Vertical oval selectors beside the connect circle.
        // Left = active input (Aether / HTTP / SOCKS; values in Input tab,
        // Aether protocol settings also there). Right = output engine
        // (Xray / Psiphon / Tor only). Forced LTR.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OvalSelector(
                    palette = palette,
                    options = listOf(
                        OvalOption("aether", "⬢", "Aether"),
                        OvalOption("http", "⇄", "HTTP"),
                        OvalOption("socks", "⇥", "SOCKS"),
                    ),
                    selected = inputMode,
                    enabled = !state.isBusy && !state.isUp,
                    onSelect = onInputModeChange,
                )
                ConnectButton(state = state, fa = fa, onClick = onConnectClick)
                OvalSelector(
                    palette = palette,
                    options = listOf(
                        OvalOption("xray", "✕", "Xray"),
                        OvalOption("psiphon", "Ψ", "Psiphon"),
                        OvalOption("tor", "🧅", "Tor"),
                        OvalOption("wireguard", "🛡", "WireGuard"),
                        OvalOption("openvpn", "🔐", "OpenVPN"),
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
            state is ConnectionState.StartingTor ||
            state is ConnectionState.StartingWireGuard ||
            state is ConnectionState.StartingOpenVpn
        val firstDone = engineActive || state is ConnectionState.StartingTun || state.isUp
        val engineDone = state is ConnectionState.StartingTun || state.isUp
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            StageStatus(strings, when (inputMode) { "http" -> "HTTP"; "socks" -> "SOCKS"; else -> "Aether" },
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
            // Box 1/3: Xray servers — bounded height, scrolls inside.
            LazyColumn(
                modifier = Modifier.fillMaxWidth().height(148.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, Cyan.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                    .padding(6.dp),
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
fun StatBox(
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

fun formatRate(bytesPerSec: Long): String = when {
    bytesPerSec >= 1_048_576L -> String.format("%.1f MB", bytesPerSec / 1_048_576.0)
    bytesPerSec >= 1024L -> String.format("%.1f KB", bytesPerSec / 1024.0)
    else -> "$bytesPerSec B"
}


data class OvalOption(val id: String, val icon: String, val label: String)

/** Vertical oval selector like Omid's screenshot: dark pill, icons
 *  stacked, selected one highlighted teal with its label. */
@Composable
fun OvalSelector(
    palette: Palette,
    options: List<OvalOption>,
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    // Fixed size for BOTH ovals (Omid: right oval must not be bigger
    // than the left/input oval even with more items, width included);
    // items share the height equally.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .width(64.dp)
            .height(208.dp)
            .clip(RoundedCornerShape(40.dp))
            .background(Color(0xFF0B1E3A).copy(alpha = 0.85f))
            .border(1.dp, Cyan.copy(alpha = 0.35f), RoundedCornerShape(40.dp))
            .padding(horizontal = 4.dp, vertical = 8.dp),
    ) {
        options.forEach { option ->
            val isSelected = option.id == selected
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(28.dp))
                    .background(
                        if (isSelected) Brush.verticalGradient(listOf(Teal, Color(0xFF0F766E)))
                        else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))
                    )
                    .clickable(enabled = enabled) { onSelect(option.id) }
                    .padding(horizontal = 2.dp, vertical = 2.dp),
            ) {
                Text(
                    option.icon,
                    color = if (isSelected) Color.White else Cyan.copy(alpha = 0.85f),
                    fontSize = if (isSelected) 20.sp else 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (isSelected) {
                    Text(option.label, color = Color.White, fontSize = 9.sp, maxLines = 1,
                        fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun ConnectButton(state: ConnectionState, fa: Boolean, onClick: () -> Unit) {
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
fun StageStatus(strings: Strings, label: String, active: Boolean, done: Boolean) {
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
fun LogoImage(modifier: Modifier = Modifier) {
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

/** Small bounded box for an uploaded engine file (OpenVPN/WireGuard). */
@Composable
fun EngineFileBox(
    palette: Palette,
    fa: Boolean,
    title: String,
    fileName: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().height(64.dp)
            .clickable { onClick() }
            .then(
                if (selected) Modifier.border(2.dp, Cyan, RoundedCornerShape(14.dp))
                else Modifier
            ),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) palette.cardSelected else palette.card,
        ),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            item {
                Text(
                    (if (selected) "✓ " else "○ ") + title,
                    color = palette.text, fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    if (fileName.isNotBlank()) fileName
                    else if (fa) "چیزی انتخاب نشده؛ از تب خروجی انتخاب/آپلود کن"
                    else "Nothing selected; select/upload in Output tab",
                    color = if (fileName.isNotBlank()) Cyan else palette.subText,
                    fontSize = 12.sp,
                )
            }
        }
    }
}
