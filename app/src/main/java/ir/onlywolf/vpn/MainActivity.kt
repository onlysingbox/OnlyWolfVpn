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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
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
    var tab by remember { mutableIntStateOf(0) }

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

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            "OnlyWolfVpn 🐺",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(16.dp),
        )
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }) {
                Text("اتصال", modifier = Modifier.padding(12.dp))
            }
            Tab(selected = tab == 1, onClick = { tab = 1 }) {
                Text("پروفایل‌ها", modifier = Modifier.padding(12.dp))
            }
            Tab(selected = tab == 2, onClick = { tab = 2 }) {
                Text("لاگ‌ها", modifier = Modifier.padding(12.dp))
            }
        }
        when (tab) {
            0 -> ConnectTab(
                state = state,
                profile = profiles.firstOrNull { it.id == selectedId },
                onConnect = { profile ->
                    val prepare = VpnService.prepare(context)
                    if (prepare != null) {
                        vpnPermissionLauncher.launch(prepare)
                    } else {
                        startVpn(profile)
                    }
                },
                onDisconnect = {
                    val intent = Intent(context, WolfVpnService::class.java).apply {
                        action = WolfVpnService.ACTION_DISCONNECT
                    }
                    context.startService(intent)
                },
            )
            1 -> ProfilesTab(
                profiles = profiles,
                selectedId = selectedId,
                onAdd = { link ->
                    runCatching { ProfileParser.parse(link) }.map { profile ->
                        scope.launch {
                            store.saveAll(profiles + profile)
                            store.select(profile.id)
                        }
                        Unit
                    }
                },
                onSelect = { scope.launch { store.select(it) } },
                onDelete = { id ->
                    scope.launch {
                        store.saveAll(profiles.filterNot { it.id == id })
                        if (selectedId == id) store.select(null)
                    }
                },
            )
            else -> LogsTab()
        }
    }
}

@Composable
private fun ConnectTab(
    state: ConnectionState,
    profile: Profile?,
    onConnect: (Profile) -> Unit,
    onDisconnect: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pingResult by remember { mutableStateOf<String?>(null) }
    var pinging by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Text(state.labelFa, style = MaterialTheme.typography.headlineSmall)
        if (state is ConnectionState.Error) {
            Text(state.message, color = MaterialTheme.colorScheme.error)
        }
        if (state is ConnectionState.KillSwitch) {
            Text(
                "${state.reason} — اینترنت مستقیم وصل نشده؛ ترافیک بلاک است.",
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text(
            if (profile != null) "پروفایل: ${profile.name} (${profile.protocol})"
            else "پروفایلی انتخاب نشده؛ از تب پروفایل‌ها کانفیگ اضافه کن",
            style = MaterialTheme.typography.bodyMedium,
        )
        // Per-stage status
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StageChip("Aether", active = state is ConnectionState.StartingAether,
                done = state is ConnectionState.StartingXray ||
                    state is ConnectionState.StartingTun || state.isUp)
            StageChip("Xray", active = state is ConnectionState.StartingXray,
                done = state is ConnectionState.StartingTun || state.isUp)
            StageChip("متصل", active = state is ConnectionState.StartingTun,
                done = state is ConnectionState.Connected)
        }
        Spacer(Modifier.height(8.dp))
        if (state.isUp || state.isBusy) {
            Button(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                Text("قطع اتصال")
            }
        } else {
            Button(
                onClick = { profile?.let(onConnect) },
                enabled = profile != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("اتصال")
            }
        }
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
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (pinging) "در حال تست پینگ…" else "تست پینگ داخل تونل")
        }
        pingResult?.let { Text(it) }
    }
}

@Composable
private fun StageChip(label: String, active: Boolean, done: Boolean) {
    FilterChip(
        selected = active || done,
        onClick = {},
        label = { Text(if (done && !active) "✓ $label" else label) },
    )
}

@Composable
private fun ProfilesTab(
    profiles: List<Profile>,
    selectedId: String?,
    onAdd: (String) -> Result<Unit>,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("کانفیگ VLESS / VMess / Trojan / Shadowsocks") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
        )
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp))
        }
        Button(
            onClick = {
                val result = onAdd(input.trim())
                if (result.isSuccess) {
                    input = ""
                    error = null
                } else {
                    error = "کانفیگ معتبر نیست: ${result.exceptionOrNull()?.message}"
                }
            },
            enabled = input.isNotBlank(),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) { Text("افزودن پروفایل") }
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(profiles, key = { it.id }) { profile ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = profile.id == selectedId,
                            onClick = { onSelect(profile.id) },
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(profile.name)
                            Text(profile.protocol.uppercase(),
                                style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { onDelete(profile.id) }) { Text("حذف") }
                    }
                }
            }
        }
    }
}

@Composable
private fun LogsTab() {
    val lines by LogBus.lines.collectAsState()
    var filter by remember { mutableStateOf<LogSource?>(null) }
    val shown = if (filter == null) lines else lines.filter { it.source == filter }
    val listState = rememberLazyListState()
    LaunchedEffect(shown.size) {
        if (shown.isNotEmpty()) listState.animateScrollToItem(shown.lastIndex)
    }
    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = filter == null, onClick = { filter = null },
                label = { Text("همه") })
            LogSource.entries.forEach { source ->
                FilterChip(selected = filter == source, onClick = { filter = source },
                    label = { Text(source.label) })
            }
            TextButton(onClick = { LogBus.clear() }) { Text("پاک‌کردن") }
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            items(shown) { line ->
                Text(
                    "${line.time} [${line.source.label}] ${line.text}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                )
            }
        }
    }
}
