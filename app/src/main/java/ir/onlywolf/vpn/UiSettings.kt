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
@Composable
fun SettingsScreen(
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
    aetherOpener: String,
    onOpenerChange: (String) -> Unit,
    aetherNat64: String,
    onNat64Change: (String) -> Unit,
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
    endpointAuto: Boolean,
    onEndpointAutoChange: (Boolean) -> Unit,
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

        // UAC-style Aether mode cards (presets); connect circle and
        // side ovals on Home are unchanged.
        if (section == "input") {
        SettingsCard(palette) {
            Column {
                Text(if (fa) "مدل اتصال Aether (به سبک UAC)" else "Aether connection mode (UAC-style)",
                    color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(if (fa) "یک مدل را انتخاب کن؛ پروتکل، ترنسپورت، فرگمنت و اسکن خودکار تنظیم می‌شود"
                     else "Pick a mode; protocol, transport, fragment and scan are set automatically",
                    color = palette.subText, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                data class Mode(val icon: String, val faT: String, val enT: String,
                    val faD: String, val enD: String, val proto: String,
                    val transport: String, val fragment: Boolean, val scan: String)
                val modes = listOf(
                    Mode("🤖","خودکار","Auto","همه‌چیز خودکار: پروتکل، ترنسپورت، SNI و اندپوینت بهترین خودش انتخاب می‌شود","Everything auto: protocol, transport, SNI and endpoint pick the best themselves","auto","auto",true,"auto"),
                    Mode("⚡","سریع","Fast","MASQUE H3 + اسکن turbo؛ کمترین تأخیر","MASQUE H3 + turbo scan; lowest latency","masque","h3",false,"turbo"),
                    Mode("🛡️","ضد فیلتر","Anti-DPI","اول MASQUE H3 با چرخش SNI، بعد H2 + فرگمنت TLS روی چند اندپوینت","MASQUE H3 SNI rotation first, then H2 + TLS fragment on several endpoints","masque","h2",true,"balanced"),
                    Mode("🔄","خودکار UAC","UAC Auto","MASQUE ← Gool ← WireGuard ← Classic","MASQUE → Gool → WireGuard → Classic","auto","h3",true,"balanced"),
                    Mode("🐺","Gool","Gool","WireGuard روی MASQUE","WireGuard over MASQUE","gool","h3",true,"balanced"),
                    Mode("🔐","WireGuard","WireGuard","وایرگارد مستقیم + نویز aggressive + پورت 443/53","Direct WireGuard + aggressive noize + ports 443/53","wg","none",true,"balanced"),
                )
                modes.forEach { m ->
                    val selected = aetherProtocol == m.proto &&
                        aetherTransport == m.transport && aetherScan == m.scan
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) Cyan.copy(alpha = 0.18f)
                                        else palette.card)
                            .border(if (selected) 2.dp else 1.dp,
                                if (selected) Cyan else palette.subText.copy(alpha = 0.3f),
                                RoundedCornerShape(14.dp))
                            .clickable {
                                onProtocolChange(m.proto)
                                onTransportChange(m.transport)
                                onFragmentChange(m.fragment)
                                onScanChange(m.scan)
                                if (m.proto == "auto" && m.transport == "auto") {
                                    onSniChange("")
                                    onOpenerChange("auto")
                                    onNat64Change("auto")
                                }
                                // NAT64 only works on Gool; Fast/
                                // Anti-DPI/WireGuard auto-disable it.
                                if (m.proto !in listOf("gool", "auto")) {
                                    onNat64Change("off")
                                } else if (m.proto == "gool") {
                                    onNat64Change("auto")
                                }
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(m.icon, fontSize = 22.sp)
                        Spacer(Modifier.size(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (fa) m.faT else m.enT, color = palette.text,
                                fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text(if (fa) m.faD else m.enD,
                                color = palette.subText, fontSize = 12.sp)
                        }
                        if (selected) Text("✓", color = Cyan, fontSize = 18.sp,
                            fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(8.dp))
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
                Spacer(Modifier.height(6.dp))
                Text(
                    if (fa) "یک SNI سالم انتخاب کن؛ لیست مخفی است، روی فلش بزن باز می‌شود. هنگام اتصال اگر انتخابت رد نشد، بقیه لیست خودکار تست می‌شوند"
                    else "Pick one healthy SNI; the list is collapsed, tap the arrow to open it. If your pick fails, the rest are auto-tested",
                    color = palette.subText, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                val selectedSni = ir.onlywolf.vpn.core.SniCatalog
                    .parse(aetherSni).firstOrNull()
                var sniOpen by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Cyan.copy(alpha = 0.14f))
                        .border(1.dp, Cyan, RoundedCornerShape(14.dp))
                        .clickable { sniOpen = !sniOpen }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(selectedSni ?: if (fa) "خودکار (چرخش لیست سالم)" else "Auto (healthy list rotation)",
                        color = palette.text, fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Text(if (sniOpen) "▲" else "▼", color = Cyan,
                        fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                if (sniOpen) {
                    Spacer(Modifier.height(8.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.dp, palette.subText.copy(alpha = 0.3f),
                                RoundedCornerShape(14.dp))
                            .padding(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selectedSni == null)
                                    Cyan.copy(alpha = 0.18f) else Color.Transparent)
                                .clickable { onSniChange(""); sniOpen = false }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (fa) "🔄 خودکار (چرخش لیست سالم)" else "🔄 Auto (healthy list rotation)",
                                color = palette.text, fontSize = 14.sp,
                                modifier = Modifier.weight(1f))
                            if (selectedSni == null) Text("✓", color = Cyan,
                                fontWeight = FontWeight.Bold)
                        }
                        ir.onlywolf.vpn.core.SniCatalog.entries.forEach { e ->
                            val sel = e.domain == selectedSni
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (sel) Cyan.copy(alpha = 0.18f)
                                                else Color.Transparent)
                                    .clickable {
                                        onSniChange(e.domain); sniOpen = false
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(e.domain, color = palette.text,
                                    fontSize = 14.sp,
                                    fontWeight = if (sel) FontWeight.Bold
                                                 else FontWeight.Normal,
                                    modifier = Modifier.weight(1f))
                                Text(if (fa) e.groupFa else e.groupEn,
                                    color = palette.subText, fontSize = 11.sp)
                                if (sel) Text("  ✓", color = Cyan,
                                    fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = aetherSni,
                    onValueChange = { onSniChange(it) },
                    placeholder = { Text("chatgpt.com") },
                    label = { Text(if (fa) "SNI دستی (اختیاری)" else "Custom SNI (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        }

        if (section == "input") {
        SettingsCard(palette) {
            Column {
                Text(if (fa) "شروع‌کننده HTTP/3 (Opener)" else "HTTP/3 initiator (Opener)",
                    color = palette.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(if (fa) "قبل از دست‌دهی H3 یک بسته STUN یا QUIC v2 می‌فرستد تا فیلتر، جریان UDP را مثل تماس ببیند و قطع نکند. خودکار = هر دو"
                     else "Sends a STUN or QUIC v2 packet before the H3 handshake so DPI sees a call-like UDP flow. Auto = both",
                    color = palette.subText, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, if (fa) "خودکار" else "Auto", aetherOpener == "auto") { onOpenerChange("auto") }
                    ChoiceChip(palette, "STUN", aetherOpener == "stun") { onOpenerChange("stun") }
                    ChoiceChip(palette, "QUIC v2", aetherOpener == "quic-v2") { onOpenerChange("quic-v2") }
                    ChoiceChip(palette, if (fa) "خاموش" else "Off", aetherOpener == "off") { onOpenerChange("off") }
                }
                Spacer(Modifier.height(14.dp))
                Text(if (fa) "NAT64 (فقط Gool؛ در Fast خودکار خاموش)" else "NAT64 (Gool only; auto-off in Fast)", color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Text(if (fa) "در Gool، هاپ WireGuard از داخل MASQUE و از راه NAT64 عمومی وصل می‌شود؛ کشور خروجی همان کشور NAT64 می‌شود"
                     else "In Gool, the WireGuard hop is dialled inside MASQUE via a public NAT64; exit country follows the NAT64",
                    color = palette.subText, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, if (fa) "خودکار" else "Auto", aetherNat64 == "auto") { onNat64Change("auto") }
                    ChoiceChip(palette, "US 🇺🇸", aetherNat64 == "US") { onNat64Change("US") }
                    ChoiceChip(palette, "GB", aetherNat64 == "GB") { onNat64Change("GB") }
                    ChoiceChip(palette, "NL", aetherNat64 == "NL") { onNat64Change("NL") }
                    ChoiceChip(palette, "FI", aetherNat64 == "FI") { onNat64Change("FI") }
                    ChoiceChip(palette, if (fa) "خاموش" else "Off", aetherNat64 == "off") { onNat64Change("off") }
                }
            }
        }
        }

        if (section == "input") {
        SettingsCard(palette) {
            Column {
                Text(strings.masqueTransport, color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                // Two rows: four chips in one row squeezed H2's text
                // vertical on narrow screens.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(palette, if (fa) "خودکار" else "Auto", aetherTransport == "auto") { onTransportChange("auto") }
                    ChoiceChip(palette, "Nothing", aetherTransport == "none") { onTransportChange("none") }
                    ChoiceChip(palette, "HTTP/3 (H3)", aetherTransport == "h3") { onTransportChange("h3") }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    ChoiceChip(palette, if (fa) "خودکار" else "Auto", aetherScan == "auto") { onScanChange("auto") }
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
                Row(modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(if (fa) "🤖 اندپوینت خودکار هنگام اتصال" else "🤖 Auto endpoint on connect",
                            color = palette.text, fontSize = 15.sp,
                            fontWeight = FontWeight.Bold)
                        Text(if (fa) "روشن باشد خودش بهترین اندپوینت را پیدا، اعمال و ذخیره می‌کند؛ لازم نیست دستی انتخاب کنی"
                             else "When on, the best endpoint is found, applied and saved itself; no manual pick needed",
                            color = palette.subText, fontSize = 12.sp)
                    }
                    Switch(checked = endpointAuto, onCheckedChange = onEndpointAutoChange)
                }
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
                    onClick = { onFindBest("auto") },
                    enabled = !endpointScan.running,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.findBest)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onFindBest("masque") },
                    enabled = !endpointScan.running,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.findBestMasque)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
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
fun SettingsCard(palette: Palette, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = palette.card),
    ) {
        Box(modifier = Modifier.padding(16.dp)) { content() }
    }
}

@Composable
fun ChoiceChip(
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
            maxLines = 1,
            softWrap = false,
            color = if (selected) Color.White else palette.subText,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

@Composable
fun VersionRow(palette: Palette, label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(label, color = palette.subText, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, color = Cyan, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun AddProfileDialog(
    palette: Palette,
    strings: Strings,
    fa: Boolean,
    onDismiss: () -> Unit,
    onAdd: (String) -> Result<String>,
) {
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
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
                    maxLines = 8,
                )
                Text(
                    if (fa) "می‌تونی چند کانفیگ رو با هم بچسبونی؛ هر کدوم تو یه خط. هیستریا۲ (hysteria2/hy2) هم مثل بقیه همین‌جا اضافه می‌شه."
                    else "You can paste several configs at once, one per line. Hysteria2 (hysteria2/hy2) works here too.",
                    color = palette.subText, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
                info?.let {
                    Text(it, color = Cyan, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp))
                }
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
                        info = null
                        error = result.exceptionOrNull()?.message
                    } else {
                        error = null
                        info = result.getOrNull()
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
fun LogsScreen(palette: Palette, strings: Strings, fa: Boolean) {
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
suspend fun tcpPingMs(profile: Profile): Long = withContext(Dispatchers.IO) {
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
