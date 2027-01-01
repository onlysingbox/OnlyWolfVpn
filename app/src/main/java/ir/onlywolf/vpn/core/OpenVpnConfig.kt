package ir.onlywolf.vpn.core

/**
 * OpenVPN .ovpn validation + rewrite for first-hop chaining.
 *
 * Only TCP profiles can go through the first hop. The embedded
 * OpenVPN3 engine does NOT support socks-proxy (silently ignored,
 * dials direct and hangs on filtered networks) but does support
 * http-proxy, so chaining uses a local HTTP CONNECT bridge that
 * dials through the first-hop SOCKS5.
 * A UDP-only profile is rejected with a clear Persian error instead
 * of a fake connect.
 */
object OpenVpnConfig {

    /** Returns a Persian error, or null when the profile can chain. */
    fun validate(text: String): String? {
        val directives = directives(text)
        if (directives.none { it.first == "remote" }) {
            return "فایل OpenVPN خط remote ندارد"
        }
        val protos = directives.filter { it.first == "proto" }
            .map { it.second.lowercase() }
        val remoteProtos = directives.filter { it.first == "remote" }
            .mapNotNull { it.second.split(Regex("\\s+")).getOrNull(2)?.lowercase() }
        val all = protos + remoteProtos
        val hasTcp = all.any { it.startsWith("tcp") }
        if (!hasTcp) {
            return "این فایل OpenVPN فقط UDP است و از داخل هاپ اول (اتر/پروکسی) " +
                "رد نمی‌شود؛ فایلی لازم است که سرورش روی TCP هم گوش بدهد " +
                "(proto tcp-client)"
        }
        return null
    }

    fun needsAuth(text: String): Boolean =
        directives(text).any { it.first == "auth-user-pass" }

    /**
     * Rewrite for chaining: force TCP, drop any existing proxy lines,
     * add http-proxy to the local CONNECT bridge, inline credentials when given.
     */
    fun rewrite(
        text: String,
        httpProxyPort: Int,
        user: String,
        pass: String,
    ): String {
        val out = mutableListOf<String>()
        var inInlineBlock = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val lower = line.lowercase()
            if (inInlineBlock) {
                out.add(raw)
                if (lower.startsWith("</")) inInlineBlock = false
                continue
            }
            if (lower.startsWith("<") && !lower.startsWith("</")) {
                inInlineBlock = true
                out.add(raw)
                continue
            }
            val directive = lower.substringBefore(' ').substringBefore('\t')
            when (directive) {
                "socks-proxy", "http-proxy", "http-proxy-option",
                "block-outside-dns", "persist-tun", "persist-key",
                "auth-user-pass", "remote-random", "connect-retry",
                "connect-retry-max", "resolv-retry" -> continue // replaced below
                "proto" -> out.add("proto tcp-client")
                "remote" -> {
                    // Strip a trailing udp proto token from remote lines.
                    val parts = line.split(Regex("\\s+")).toMutableList()
                    if (parts.size > 3 && parts[3].lowercase().startsWith("udp")) {
                        parts[3] = "tcp-client"
                    }
                    out.add(parts.joinToString(" "))
                }
                else -> out.add(raw)
            }
        }
        out.add("http-proxy 127.0.0.1 $httpProxyPort")
        // Only one proto line: a duplicate at the end can make
        // OpenVPN3 reject the profile.
        if (out.none { it.trim().lowercase().startsWith("proto ") }) {
            out.add("proto tcp-client")
        }
        out.add("connect-retry 5 30")
        if (user.isNotBlank()) {
            out.add("<auth-user-pass>")
            out.add(user)
            out.add(pass)
            out.add("</auth-user-pass>")
        }
        return out.joinToString("\n")
    }

    private fun directives(text: String): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        var inInlineBlock = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val lower = line.lowercase()
            if (inInlineBlock) {
                if (lower.startsWith("</")) inInlineBlock = false
                continue
            }
            if (lower.startsWith("<")) { inInlineBlock = true; continue }
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            val parts = line.split(Regex("\\s+"), limit = 2)
            result.add(parts[0].lowercase() to (parts.getOrNull(1) ?: ""))
        }
        return result
    }
}
