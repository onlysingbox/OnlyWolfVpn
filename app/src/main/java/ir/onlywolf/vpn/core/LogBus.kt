package ir.onlywolf.vpn.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogSource(val label: String) {
    SYSTEM("سیستم"), AETHER("Aether"), XRAY("Xray"), PSIPHON("Psiphon"), TOR("Tor"), PROXY("Proxy"), TUN("TUN"), OPENVPN("OpenVPN")
}

data class LogLine(val time: String, val source: LogSource, val text: String)

/** Bounded in-memory log shared between the VPN service and the UI. */
object LogBus {
    private const val MAX_LINES = 600
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val _lines = MutableStateFlow<List<LogLine>>(emptyList())
    val lines: StateFlow<List<LogLine>> = _lines.asStateFlow()

    @Synchronized
    fun log(source: LogSource, text: String) {
        val line = LogLine(fmt.format(Date()), source, text.trimEnd())
        if (line.text.isBlank()) return
        _lines.value = (_lines.value + line).takeLast(MAX_LINES)
    }

    @Synchronized
    fun clear() { _lines.value = emptyList() }
}
