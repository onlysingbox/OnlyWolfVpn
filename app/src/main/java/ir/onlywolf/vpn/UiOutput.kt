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
fun OutputScreen(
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
    torBridge: String,
    onTorBridgeChange: (String) -> Unit,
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
                    ChoiceChip(palette, "WireGuard", engine == "wireguard") { onEngineChange("wireguard") }
                    ChoiceChip(palette, "OpenVPN", engine == "openvpn") { onEngineChange("openvpn") }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    when (engine) {
                        "psiphon" -> if (fa) "سایفون جای Xray؛ کانفیگ لازم نیست."
                            else "Psiphon instead of Xray; no config needed."
                        "tor" -> if (fa) "تور جای Xray؛ کانفیگ لازم نیست، کندتر است."
                            else "Tor instead of Xray; no config needed, slower."
                        "wireguard" -> if (fa) "وایرگارد از داخل هاپ اول؛ فایل .conf را پایین آپلود کن. از پروکسی HTTP رد نمی‌شود."
                            else "WireGuard through the first hop; upload a .conf below. Not via HTTP proxy."
                        "openvpn" -> if (fa) "OpenVPN فقط TCP از داخل هاپ اول؛ فایل .ovpn را پایین آپلود کن."
                            else "OpenVPN TCP only through the first hop; upload a .ovpn below."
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
                    "US" to "United States (آمریکا)", "DE" to "Germany",
                    "NL" to "Netherlands", "GB" to "United Kingdom",
                    "FR" to "France", "CA" to "Canada", "CH" to "Switzerland",
                    "SE" to "Sweden", "SG" to "Singapore", "JP" to "Japan",
                )
                CountryDropdown(
                    palette = palette,
                    options = countries.map { (code, name) ->
                        code to ((if (code.isNotBlank() && code in psiphonRegions) "✓ " else "") +
                            if (code.isBlank()) name else "$code $name")
                    },
                    selected = psiphonRegion,
                    onSelect = onPsiphonRegionChange,
                )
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
                    "us" to "United States (آمریکا)", "de" to "Germany",
                    "nl" to "Netherlands", "gb" to "United Kingdom",
                    "fr" to "France", "ca" to "Canada", "ch" to "Switzerland",
                    "se" to "Sweden", "sg" to "Singapore", "jp" to "Japan",
                )
                CountryDropdown(
                    palette = palette,
                    options = torCountries.map { (code, name) ->
                        code to if (code.isBlank()) name else "${code.uppercase()} $name"
                    },
                    selected = torRegion,
                    onSelect = onTorRegionChange,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    if (fa) "پل تور (Bridge)" else "Tor bridge",
                    color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (fa) "با اتر معمولاً پل لازم نیست؛ اگر تور وصل نشد obfs4 یا snowflake را امتحان کن."
                    else "Through Aether bridges are usually unneeded; if Tor fails try obfs4 or snowflake.",
                    color = palette.subText, fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                CountryDropdown(
                    palette = palette,
                    options = listOf(
                        "none" to if (fa) "بدون پل" else "No bridge",
                        "obfs4" to "obfs4",
                        "snowflake" to "Snowflake",
                        "meek" to "Meek (Azure)",
                    ),
                    selected = torBridge,
                    onSelect = onTorBridgeChange,
                )
            }
        }
        // Hidden (collapsible) WireGuard / OpenVPN upload sections,
        // like the Xray profiles section below.
        UploadConfigSection(palette, fa, kind = "wireguard")
        UploadConfigSection(palette, fa, kind = "openvpn")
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
                // Xray box scrolls internally (bounded height).
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                items(profiles, key = { it.id }) { profile ->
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
}

// Collapsed country selector: tap the header (with arrow) to expand the
// list below; selecting a country collapses it again.
@Composable
fun CountryDropdown(
    palette: Palette,
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selected }?.second
        ?: options.firstOrNull()?.second ?: ""
    Column {
        Row(
            modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.chipBg)
                .border(1.dp, Cyan.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                selectedLabel, color = palette.text, fontSize = 15.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
            )
            Text(
                if (expanded) "▲" else "▼",
                color = Cyan, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            )
        }
        if (expanded) {
            Spacer(Modifier.height(6.dp))
            Column(
                modifier = Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.chipBg)
                    .padding(vertical = 4.dp),
            ) {
                options.forEach { (code, label) ->
                    val isSelected = code == selected
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .background(
                                if (isSelected) palette.cardSelected else Color.Transparent
                            )
                            .clickable {
                                onSelect(code)
                                expanded = false
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (isSelected) "✓" else "○",
                            color = if (isSelected) Cyan else palette.subText,
                            fontSize = 15.sp,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                        Text(
                            label, color = palette.text, fontSize = 15.sp,
                            fontWeight = if (isSelected) FontWeight.Bold
                                else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Collapsible upload section for WireGuard (.conf) / OpenVPN (.ovpn).
 * The file is picked from the phone (SAF), validated, and stored in
 * settings prefs; the service reads it at connect time.
 */
@Composable
fun UploadConfigSection(palette: Palette, fa: Boolean, kind: String) {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    }
    var expanded by remember { mutableStateOf(false) }
    var fileName by remember {
        mutableStateOf(prefs.getString(
            if (kind == "wireguard") "wg_name" else "ovpn_name", "") ?: "")
    }
    var message by remember { mutableStateOf<String?>(null) }
    var ovpnUser by remember {
        mutableStateOf(prefs.getString("ovpn_user", "") ?: "")
    }
    var ovpnPass by remember {
        mutableStateOf(prefs.getString("ovpn_pass", "") ?: "")
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: kind
        val text = runCatching {
            context.contentResolver.openInputStream(uri)
                ?.bufferedReader()?.readText()
        }.getOrNull()
        if (text.isNullOrBlank()) {
            message = if (fa) "فایل خوانده نشد" else "Could not read file"
            return@rememberLauncherForActivityResult
        }
        if (kind == "wireguard") {
            runCatching { ir.onlywolf.vpn.core.WireGuardConfig.parseConf(text) }
                .onSuccess { outbound ->
                    prefs.edit()
                        .putString("wg_outbound", outbound.toString())
                        .putString("wg_name", name).apply()
                    fileName = name
                    message = if (fa) "فایل وایرگارد ذخیره شد ✓"
                        else "WireGuard file saved ✓"
                }
                .onFailure {
                    message = it.message ?: "WireGuard .conf invalid"
                }
        } else {
            val error = ir.onlywolf.vpn.core.OpenVpnConfig.validate(text)
            if (error != null) {
                message = error
            } else {
                prefs.edit()
                    .putString("ovpn_config", text)
                    .putString("ovpn_name", name).apply()
                fileName = name
                message = if (fa) "فایل OpenVPN ذخیره شد ✓"
                    else "OpenVPN file saved ✓"
            }
        }
    }
    SettingsCard(palette) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (kind == "wireguard")
                        if (fa) "وایرگارد (فایل .conf)" else "WireGuard (.conf file)"
                    else
                        if (fa) "OpenVPN (فایل .ovpn)" else "OpenVPN (.ovpn file)",
                    color = palette.text, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(if (expanded) "▲" else "▼", color = Cyan,
                    fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            if (expanded) {
              LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 210.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
              ) {
               item {
                Text(
                    when {
                        fileName.isNotBlank() ->
                            (if (fa) "فایل فعلی: " else "Current file: ") + fileName
                        kind == "wireguard" ->
                            if (fa) "فایلی آپلود نشده؛ .conf را از گوشی انتخاب کن."
                            else "No file yet; pick a .conf from your phone."
                        else ->
                            if (fa) "فایلی آپلود نشده؛ .ovpn (فقط TCP) را از گوشی انتخاب کن."
                            else "No file yet; pick a .ovpn (TCP only) from your phone."
                    },
                    color = palette.subText, fontSize = 13.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { launcher.launch(arrayOf("*/*")) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Blue, contentColor = Color.White),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(if (fa) "آپلود از گوشی" else "Upload from phone",
                            fontSize = 13.sp)
                    }
                    if (fileName.isNotBlank()) {
                        Button(
                            onClick = {
                                if (kind == "wireguard") {
                                    prefs.edit().remove("wg_outbound")
                                        .remove("wg_name").apply()
                                } else {
                                    prefs.edit().remove("ovpn_config")
                                        .remove("ovpn_name").apply()
                                }
                                fileName = ""
                                message = null
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Red.copy(alpha = 0.85f),
                                contentColor = Color.White),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(if (fa) "حذف" else "Delete", fontSize = 13.sp)
                        }
                    }
                }
                if (kind == "openvpn") {
                    OutlinedTextField(
                        value = ovpnUser,
                        onValueChange = {
                            ovpnUser = it
                            prefs.edit().putString("ovpn_user", it.trim()).apply()
                        },
                        label = {
                            Text(if (fa) "نام کاربری OpenVPN (اگر لازم دارد)"
                                else "OpenVPN username (if required)")
                        },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                    )
                    OutlinedTextField(
                        value = ovpnPass,
                        onValueChange = {
                            ovpnPass = it
                            prefs.edit().putString("ovpn_pass", it).apply()
                        },
                        label = {
                            Text(if (fa) "رمز OpenVPN" else "OpenVPN password")
                        },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                    )
                }
                message?.let {
                    Text(it, color = Cyan, fontSize = 12.sp)
                }
               }
              }
            }
        }
    }
}
