package ir.onlywolf.vpn

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
private val BgTop = Color(0xFF020617)
private val BgMid = Color(0xFF082F6B)
private val BgBottom = Color(0xFF0B1E4B)
private val Cyan = Color(0xFF22D3EE)
private val Blue = Color(0xFF2563EB)
private val DeepBlue = Color(0xFF1E3A8A)
private val Green = Color(0xFF22C55E)
private val Teal = Color(0xFF14B8A6)
private val Orange = Color(0xFFF59E0B)
private val Red = Color(0xFFEF4444)
private val CardBlue = Color(0xFF0F2A5C)
private val CardBlueSelected = Color(0xFF155E9C)

private val WolfColorScheme = darkColorScheme(
    primary = Cyan,
    onPrimary = Color(0xFF082F49),
    secondary = Blue,
    background = BgTop,
    surface = CardBlue,
    onSurface = Color.White,
    error = Red,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            MaterialTheme(colorScheme = WolfColorScheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = BgTop) {
                    WolfApp()
                }
            }
        }
    }
}

@Composable
private fun WolfApp() {
    val context = LocalContext.current
    val store = remember { ProfileStore(context.applicationContext) }
    val profiles by store.profiles.collectAsState(initial = emptyList())
    val selectedId by store.selectedId.collectAsState(initial = null)
    val state by WolfVpnService.state.collectAsState()
    val scope = rememberCoroutineScope()
    var showLogs by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }

    fun startVpn(profile: Profile) {
        val intent = Intent(context, WolfVpnService::class.java).apply {
            action = WolfVpnService.ACTION_CONNECT
            putExtra(WolfVpnService.EXTRA_OUTBOUND_JSON, profile.outboundJson)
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
                list.firstOrNull { it.id == sel }?.let { startVpn(it) }
            }
        }
    }

    val selectedProfile = profiles.firstOrNull { it.id == selectedId }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(BgTop, BgMid, BgBottom, BgTop))
            ),
    ) {
        if (showLogs) {
            LogsScreen(onBack = { showLogs = false })
        } else {
            HomeScreen(
                state = state,
                profiles = profiles,
                selectedId = selectedId,
                onConnectClick = {
                    when {
                        state.isUp || state.isBusy -> {
                            val intent = Intent(context, WolfVpnService::class.java).apply {
                                action = WolfVpnService.ACTION_DISCONNECT
                            }
                            context.startService(intent)
                        }
                        selectedProfile == null -> showAddDialog = true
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
                onLogsClick = { showLogs = true },
            )
        }
    }

    if (showAddDialog) {
        AddProfileDialog(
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

@Composable
private fun HomeScreen(
    state: ConnectionState,
    profiles: List<Profile>,
    selectedId: String?,
    onConnectClick: () -> Unit,
    onAddClick: () -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onLogsClick: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pingResult by remember { mutableStateOf<String?>(null) }
    var pinging by remember { mutableStateOf(false) }
    // Per-profile server ping (TCP connect time to host:port), shown next to
    // each profile name. Value null = not tested yet, -1 = unreachable.
    var profilePings by remember { mutableStateOf<Map<String, Long?>>(emptyMap()) }
    var pingingProfiles by remember { mutableStateOf<Set<String>>(emptySet()) }

    fun pingProfile(profile: Profile) {
        if (profile.id in pingingProfiles) return
        pingingProfiles = pingingProfiles + profile.id
        scope.launch {
            val ms = tcpPingMs(profile)
            profilePings = profilePings + (profile.id to ms)
            pingingProfiles = pingingProfiles - profile.id
        }
    }

    fun pingAllProfiles() {
        profiles.forEach { pingProfile(it) }
    }

    // Ping every server once when the list first loads / a profile is added.
    LaunchedEffect(profiles.map { it.id }) {
        profiles.filter { it.id !in profilePings }.forEach { pingProfile(it) }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Header: logo top-left, title center, logs button top-right.
        Box(modifier = Modifier.fillMaxWidth().height(64.dp)) {
            Image(
                painter = painterResource(R.drawable.logo),
                contentDescription = "OnlyWolfVPN",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .align(AbsoluteAlignment.TopLeft)
                    .size(60.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, Cyan.copy(alpha = 0.7f), RoundedCornerShape(14.dp)),
            )
            Text(
                "OnlyWolfVPN",
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center),
            )
            Button(
                onClick = onLogsClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DeepBlue,
                    contentColor = Cyan,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.align(AbsoluteAlignment.TopRight),
            ) {
                Text("لاگ‌ها", fontSize = 13.sp)
            }
        }

        Spacer(Modifier.height(18.dp))

        ConnectButton(state = state, onClick = onConnectClick)

        Spacer(Modifier.height(12.dp))

        // Aether / Xray status under the round button, small font.
        val aetherDone = state is ConnectionState.StartingXray ||
            state is ConnectionState.StartingTun || state.isUp
        val xrayDone = state is ConnectionState.StartingTun || state.isUp
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            StageStatus(
                label = "Aether",
                active = state is ConnectionState.StartingAether,
                done = aetherDone,
            )
            StageStatus(
                label = "Xray",
                active = state is ConnectionState.StartingXray,
                done = xrayDone,
            )
            StageStatus(
                label = "TUN",
                active = state is ConnectionState.StartingTun,
                done = state is ConnectionState.Connected,
            )
        }
        Text(
            state.labelFa,
            color = when {
                state is ConnectionState.Connected -> Green
                state is ConnectionState.KillSwitch || state is ConnectionState.Error -> Red
                state.isBusy -> Orange
                else -> Color(0xFFBFDBFE)
            },
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (state is ConnectionState.Error) {
            Text(
                state.message,
                color = Red,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )
        }
        if (state is ConnectionState.KillSwitch) {
            Text(
                "${state.reason} — اینترنت مستقیم وصل نشده؛ ترافیک بلاک است.",
                color = Red,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.height(10.dp))

        OutlinedButton(
            onClick = {
                pinging = true
                pingResult = null
                scope.launch {
                    val ms = WolfVpnService.pingThroughTunnel()
                    pingResult = if (ms != null) "پینگ داخل تونل: ${ms}ms"
                        else "پینگ ناموفق (تونل وصل نیست؟)"
                    pinging = false
                }
            },
            enabled = !pinging,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(if (pinging) "در حال تست پینگ…" else "تست پینگ داخل تونل", fontSize = 13.sp)
        }
        pingResult?.let {
            Text(it, color = Color(0xFFBFDBFE), fontSize = 12.sp)
        }

        Spacer(Modifier.height(16.dp))

        // Profiles under the connect button, with a + add button.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "پروفایل‌ها",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { pingAllProfiles() },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Cyan),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.padding(end = 8.dp),
            ) {
                Text("تست پینگ همه", fontSize = 12.sp)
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
                "هنوز پروفایلی نیست؛ با دکمه + کانفیگ Xray رو اضافه کن",
                color = Color(0xFFBFDBFE),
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
                            containerColor = if (selected) CardBlueSelected else CardBlue,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (selected) "✓" else "○",
                                color = if (selected) Cyan else Color(0xFF93C5FD),
                                fontSize = 18.sp,
                                modifier = Modifier.padding(horizontal = 6.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        profile.name,
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    )
                                    // Server ping next to the name; tap to retest.
                                    val pingMs = profilePings[profile.id]
                                    val pingValue = pingMs ?: -2L
                                    val pingText = when {
                                        profile.id in pingingProfiles -> "…"
                                        pingMs == null -> "—"
                                        pingValue < 0 -> "تایم‌اوت"
                                        else -> "${pingMs}ms"
                                    }
                                    val pingColor = when {
                                        pingMs == null || profile.id in pingingProfiles ->
                                            Color(0xFF93C5FD)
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
                                            .background(Color(0xFF020617).copy(alpha = 0.55f))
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
                                Text("حذف", fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectButton(state: ConnectionState, onClick: () -> Unit) {
    val colors = when {
        state is ConnectionState.Connected -> listOf(Teal, Green)
        state is ConnectionState.KillSwitch -> listOf(Red, Orange)
        state.isBusy -> listOf(Orange, Color(0xFFD97706))
        else -> listOf(Cyan, Blue, DeepBlue)
    }
    val mainText = when {
        state is ConnectionState.Connected -> "DISCONNECT"
        state.isBusy -> "…"
        state is ConnectionState.KillSwitch -> "DISCONNECT"
        else -> "CONNECT"
    }
    Box(
        modifier = Modifier
            .size(190.dp)
            .shadow(24.dp, CircleShape)
            .clip(CircleShape)
            .background(Brush.radialGradient(colors))
            .border(3.dp, Cyan.copy(alpha = 0.8f), CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                mainText,
                color = Color.White,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                state.labelFa,
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun StageStatus(label: String, active: Boolean, done: Boolean) {
    val color = when {
        done -> Green
        active -> Orange
        else -> Color(0xFF64748B)
    }
    val statusFa = when {
        done -> "متصل"
        active -> "در حال اتصال…"
        else -> "قطع"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            " $label: $statusFa",
            color = color,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun AddProfileDialog(
    onDismiss: () -> Unit,
    onAdd: (String) -> Result<Unit>,
) {
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardBlue,
        title = {
            Text("افزودن کانفیگ", color = Color.White, fontWeight = FontWeight.Bold)
        },
        text = {
            Column {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("کانفیگ VLESS / VMess / Trojan / Shadowsocks") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 5,
                )
                error?.let {
                    Text(
                        it,
                        color = Red,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val result = onAdd(input.trim())
                    if (result.isFailure) {
                        error = "کانفیگ معتبر نیست: ${result.exceptionOrNull()?.message}"
                    }
                },
                enabled = input.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Blue,
                    contentColor = Color.White,
                ),
            ) { Text("افزودن") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("انصراف", color = Cyan)
            }
        },
    )
}

@Composable
private fun LogsScreen(onBack: () -> Unit) {
    val lines by LogBus.lines.collectAsState()
    var filter by remember { mutableStateOf<LogSource?>(null) }
    val shown = if (filter == null) lines else lines.filter { it.source == filter }
    val listState = rememberLazyListState()
    LaunchedEffect(shown.size) {
        if (shown.isNotEmpty()) listState.animateScrollToItem(shown.lastIndex)
    }
    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onBack,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DeepBlue,
                    contentColor = Cyan,
                ),
                shape = RoundedCornerShape(12.dp),
            ) { Text("بازگشت") }
            Text(
                "لاگ‌ها",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = filter == null,
                onClick = { filter = null },
                label = { Text("همه") },
                colors = FilterChipDefaults.filterChipColors(
                    labelColor = Color.White,
                    selectedContainerColor = Blue,
                    selectedLabelColor = Color.White,
                ),
            )
            LogSource.entries.forEach { source ->
                FilterChip(
                    selected = filter == source,
                    onClick = { filter = source },
                    label = { Text(source.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        labelColor = Color.White,
                        selectedContainerColor = Blue,
                        selectedLabelColor = Color.White,
                    ),
                )
            }
            TextButton(onClick = { LogBus.clear() }) {
                Text("پاک‌کردن", color = Cyan)
            }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            items(shown) { line ->
                Text(
                    "${line.time} [${line.source.label}] ${line.text}",
                    color = Color(0xFFE0F2FE),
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
