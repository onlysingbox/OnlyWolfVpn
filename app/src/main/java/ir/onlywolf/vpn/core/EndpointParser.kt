package ir.onlywolf.vpn.core

/** Parse the endpoint Aether actually validated from its log lines. */
object EndpointParser {
    private val ipPort = Regex("""\b(\d{1,3}(?:\.\d{1,3}){3}:\d{1,5})\b""")
    // IPv6 endpoint as Aether/UAC log it: [2606:4700::1]:443
    private val ip6Port = Regex("""(\[[0-9a-fA-F:]+\]:\d{1,5})""")

    fun validPeer(raw: String): String? {
        val v = raw.trim()
        // IPv6 [addr]:port (Irancell IPv6+H2 path)
        Regex("""^\[([0-9a-fA-F:]+)\]:(\d{1,5})$""").matchEntire(v)?.let { m ->
            val port = m.groupValues[2].toIntOrNull() ?: return null
            if (port !in 1..65535 || ':' !in m.groupValues[1]) return null
            if (m.groupValues[1] == "::1") return null
            return v
        }
        val m = Regex("""^(\d{1,3}(?:\.\d{1,3}){3}):(\d{1,5})$""").matchEntire(v) ?: return null
        val port = m.groupValues[2].toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        if (m.groupValues[1].split('.').any { (it.toIntOrNull() ?: 999) > 255 }) return null
        if (v.startsWith("127.") || v.startsWith("0.")) return null
        return v
    }

    private fun firstPeer(line: String): String? =
        ip6Port.findAll(line).map { it.value }.firstNotNullOfOrNull { validPeer(it) }
            ?: ipPort.findAll(line).map { it.value }.firstNotNullOfOrNull { validPeer(it) }

    /**
     * Endpoint from a validated tunnel. Aether logs the chosen edge
     * ("using cloudflare edge 188.114.97.1:4500", "validating WireGuard
     * tunnel with 188.114.97.1:4500") BEFORE the validated line, which
     * itself carries no ip:port; exit/socks lines must not win.
     */
    fun validatedEndpoint(lines: List<String>, protocol: String): String? {
        val joined = lines.joinToString("\n").lowercase()
        val validated = if (protocol == "wg") {
            "wireguard tunnel validated" in joined || "tunnel validated" in joined
        } else {
            "tunnel validated" in joined || "connect-ip status: 200" in joined
        }
        if (!validated) return null
        return chosenEndpoint(lines)
    }

    /** Newest explicitly-chosen edge endpoint in the lines, if any. */
    fun chosenEndpoint(lines: List<String>): String? {
        val markers = listOf(
            "using cloudflare edge",
            "validating wireguard tunnel with",
            "retrying last known-good wireguard endpoint",
            "masque transport:",
            "connecting tcp to",
            "using gateway",
            "selected endpoint",
            "best endpoint",
        )
        for (line in lines.asReversed()) {
            val low = line.lowercase()
            if ("exit:" in low || "socks5" in low || "no valid data" in low) continue
            if (markers.any { it in low }) firstPeer(line)?.let { return it }
        }
        // Fallback: newest ip:port that is not exit/socks/stale noise.
        for (line in lines.asReversed()) {
            val low = line.lowercase()
            if ("exit:" in low || "socks5" in low || "no valid data" in low) continue
            firstPeer(line)?.let { return it }
        }
        return null
    }
}
