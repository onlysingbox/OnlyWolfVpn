package ir.onlywolf.vpn.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.UUID

/** A saved share-link profile. [outboundJson] is the Xray outbound object. */
data class Profile(
    val id: String,
    val name: String,
    val protocol: String,
    val link: String,
    val outboundJson: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("protocol", protocol)
        .put("link", link).put("outboundJson", outboundJson)

    companion object {
        fun fromJson(o: JSONObject) = Profile(
            id = o.getString("id"),
            name = o.optString("name", "بدون نام"),
            protocol = o.optString("protocol", "?"),
            link = o.optString("link", ""),
            outboundJson = o.getString("outboundJson"),
        )
    }
}

/**
 * Parses VLESS / VMess / Trojan / Shadowsocks / Hysteria2 share links into Xray outbound
 * JSON (pre-v26.12.22 nested vnext/servers format, matching the pinned core).
 * The dialerProxy sockopt is injected later by [XrayConfig].
 */
object ProfileParser {

    data class BulkResult(
        val profiles: List<Profile>,
        val errors: List<String>,
        val duplicates: Int,
    )

    private val linkRegex = Regex("""(?i)(?:vless|vmess|trojan|ss|hysteria2|hy2)://[^\s<>"']+""")

    /** Parse many pasted configs at once (newline/space separated, mixed
     *  protocols, or a base64 subscription blob). Dedupes by exact link. */
    fun parseMany(textRaw: String): BulkResult {
        var text = textRaw.trim()
        if (!linkRegex.containsMatchIn(text)) {
            // Maybe a base64 subscription blob containing the links.
            runCatching { String(b64Decode(text)) }.getOrNull()
                ?.takeIf { linkRegex.containsMatchIn(it) }
                ?.let { text = it }
        }
        val links = linkRegex.findAll(text)
            .map { it.value.trimEnd(',', ';', ')', ']', '}', '.') }
            .toList()
        if (links.isEmpty()) {
            return BulkResult(emptyList(), listOf("کانفیگی پیدا نشد (vless/vmess/trojan/ss/hysteria2/hy2)"), 0)
        }
        val seen = mutableSetOf<String>()
        val profiles = mutableListOf<Profile>()
        val errors = mutableListOf<String>()
        var duplicates = 0
        for (link in links) {
            if (!seen.add(link)) { duplicates++; continue }
            runCatching { parse(link) }
                .onSuccess { profiles.add(it) }
                .onFailure { errors.add("${link.take(28)}…: ${it.message}") }
        }
        return BulkResult(profiles, errors, duplicates)
    }

    fun parse(linkRaw: String): Profile {
        val link = linkRaw.trim()
        val lower = link.lowercase()
        val outbound = when {
            lower.startsWith("vless://") -> parseVless(link)
            lower.startsWith("vmess://") -> parseVmess(link)
            lower.startsWith("trojan://") -> parseTrojan(link)
            lower.startsWith("ss://") -> parseShadowsocks(link)
            lower.startsWith("hysteria2://") || lower.startsWith("hy2://") ->
                parseHysteria2(link)
            else -> throw IllegalArgumentException(
                "پروتکل پشتیبانی نمی‌شود (vless/vmess/trojan/ss/hysteria2/hy2)")
        }
        val name = outbound.remove("_name") as? String
        val protocol = outbound.getString("protocol")
            .let { if (it == "hysteria") "hysteria2" else it }
        return Profile(
            id = UUID.randomUUID().toString(),
            name = name?.takeIf { it.isNotBlank() } ?: protocol.uppercase(),
            protocol = protocol,
            link = link,
            outboundJson = outbound.toString(),
        )
    }

    // ---------- VLESS / Trojan (URL-style) ----------

    private fun parseVless(link: String): JSONObject {
        val u = parseUrl(link.removePrefix("vless://"))
        val q = u.query
        val user = JSONObject()
            .put("id", u.userInfo)
            .put("encryption", q["encryption"] ?: "none")
        q["flow"]?.takeIf { it.isNotBlank() }?.let { user.put("flow", it) }
        val outbound = JSONObject()
            .put("protocol", "vless")
            .put("settings", JSONObject().put("vnext", JSONArray().put(
                JSONObject().put("address", u.host).put("port", u.port)
                    .put("users", JSONArray().put(user))
            )))
            .put("streamSettings", streamSettings(q, defaultSecurity = "none"))
        outbound.put("_name", u.name)
        return outbound
    }

    private fun parseTrojan(link: String): JSONObject {
        val u = parseUrl(link.removePrefix("trojan://"))
        val outbound = JSONObject()
            .put("protocol", "trojan")
            .put("settings", JSONObject().put("servers", JSONArray().put(
                JSONObject().put("address", u.host).put("port", u.port)
                    .put("password", u.userInfo)
            )))
            .put("streamSettings", streamSettings(u.query, defaultSecurity = "tls"))
        outbound.put("_name", u.name)
        return outbound
    }

    // ---------- VMess (base64 JSON) ----------

    private fun parseVmess(link: String): JSONObject {
        val json = JSONObject(String(b64Decode(link.removePrefix("vmess://").substringBefore('#'))))
        val user = JSONObject()
            .put("id", json.getString("id"))
            .put("alterId", json.optString("aid", "0").toIntOrNull() ?: 0)
            .put("security", json.optString("scy", "auto").ifBlank { "auto" })
        val q = mutableMapOf<String, String>()
        q["type"] = json.optString("net", "tcp").ifBlank { "tcp" }
        q["security"] = if (json.optString("tls") == "tls") "tls" else "none"
        json.optString("sni").takeIf { it.isNotBlank() }?.let { q["sni"] = it }
        json.optString("fp").takeIf { it.isNotBlank() }?.let { q["fp"] = it }
        json.optString("alpn").takeIf { it.isNotBlank() }?.let { q["alpn"] = it }
        json.optString("host").takeIf { it.isNotBlank() }?.let { q["host"] = it }
        json.optString("path").takeIf { it.isNotBlank() }?.let { q["path"] = it }
        if (json.optString("type") == "http") q["headerType"] = "http"
        val outbound = JSONObject()
            .put("protocol", "vmess")
            .put("settings", JSONObject().put("vnext", JSONArray().put(
                JSONObject()
                    .put("address", json.getString("add"))
                    .put("port", json.optString("port").toInt())
                    .put("users", JSONArray().put(user))
            )))
            .put("streamSettings", streamSettings(q, defaultSecurity = "none"))
        outbound.put("_name", json.optString("ps"))
        return outbound
    }

    // ---------- Shadowsocks ----------

    private fun parseShadowsocks(link: String): JSONObject {
        var rest = link.removePrefix("ss://")
        var name = ""
        if ('#' in rest) {
            name = urlDecode(rest.substringAfter('#'))
            rest = rest.substringBefore('#')
        }
        rest = rest.substringBefore('?') // plugin params are not supported
        val method: String
        val password: String
        val host: String
        val port: Int
        if ('@' in rest) {
            // SIP002: base64(method:password)@host:port  (or plain method:password@)
            val userInfo = rest.substringBeforeLast('@')
            val hostPort = rest.substringAfterLast('@')
            val decoded = if (':' in userInfo) userInfo
                else String(b64Decode(userInfo))
            method = decoded.substringBefore(':')
            password = decoded.substringAfter(':')
            val hp = splitHostPort(hostPort)
            host = hp.first; port = hp.second
        } else {
            // Legacy: base64(method:password@host:port)
            val decoded = String(b64Decode(rest))
            val userInfo = decoded.substringBeforeLast('@')
            val hostPort = decoded.substringAfterLast('@')
            method = userInfo.substringBefore(':')
            password = userInfo.substringAfter(':')
            val hp = splitHostPort(hostPort)
            host = hp.first; port = hp.second
        }
        val outbound = JSONObject()
            .put("protocol", "shadowsocks")
            .put("settings", JSONObject().put("servers", JSONArray().put(
                JSONObject().put("address", host).put("port", port)
                    .put("method", method).put("password", password)
            )))
        outbound.put("_name", name)
        return outbound
    }


    // ---------- Hysteria2 (inside Xray output, no separate button) ----------

    private fun parseHysteria2(link: String): JSONObject {
        val rest = link.substringAfter("://")
        var s = rest
        var name = ""
        if ('#' in s) {
            name = urlDecode(s.substringAfter('#'))
            s = s.substringBefore('#')
        }
        var query = emptyMap<String, String>()
        if ('?' in s) {
            query = s.substringAfter('?').split('&').filter { it.isNotBlank() }
                .associate {
                    urlDecode(it.substringBefore('=')) to
                        urlDecode(it.substringAfter('=', ""))
                }
            s = s.substringBefore('?')
        }
        s = s.trimEnd('/')
        val auth = if ('@' in s) urlDecode(s.substringBeforeLast('@')) else ""
        val hostPort = s.substringAfterLast('@').substringBefore('/')
        // Port hopping forms: host:443,20000-30000 or ?mport=20000-30000.
        // Pinned Xray hysteria outbound takes a single port, so the
        // first port is used.
        val host: String
        var port = 443
        if (hostPort.startsWith("[")) {
            host = hostPort.substringAfter('[').substringBefore(']')
            hostPort.substringAfter("]:", "").substringBefore(',')
                .substringBefore('-').toIntOrNull()?.let { port = it }
        } else if (':' in hostPort) {
            host = hostPort.substringBeforeLast(':')
            hostPort.substringAfterLast(':').substringBefore(',')
                .substringBefore('-').toIntOrNull()?.let { port = it }
        } else {
            host = hostPort
        }
        query["mport"]?.substringBefore(',')?.substringBefore('-')
            ?.toIntOrNull()?.let { if (':' !in hostPort) port = it }
        require(host.isNotBlank()) { "آدرس سرور هیستریا۲ خالی است" }
        require(auth.isNotBlank()) { "پسورد هیستریا۲ در کانفیگ نیست" }

        val tls = JSONObject()
        tls.put("serverName",
            query["sni"]?.takeIf { it.isNotBlank() }
                ?: query["peer"]?.takeIf { it.isNotBlank() } ?: host)
        val alpn = query["alpn"]?.takeIf { it.isNotBlank() }
            ?.split(",")?.map { it.trim() } ?: listOf("h3")
        tls.put("alpn", JSONArray(alpn))
        query["fp"]?.takeIf { it.isNotBlank() }
            ?.let { tls.put("fingerprint", it) }
        // insecure=1 cannot skip verification in Xray >= 26
        // (allowInsecure removed); pinSHA256 is the working form.
        (query["pinSHA256"] ?: query["pcs"])?.takeIf { it.isNotBlank() }
            ?.let { tls.put("pinnedPeerCertSha256", it.lowercase()) }
        query["vcn"]?.takeIf { it.isNotBlank() }
            ?.let { tls.put("verifyPeerCertByName", it) }

        val stream = JSONObject()
            .put("network", "hysteria")
            .put("security", "tls")
            .put("tlsSettings", tls)
            .put("hysteriaSettings", JSONObject()
                .put("version", 2).put("auth", auth))
        val obfs = query["obfs"]?.lowercase()
        if (!obfs.isNullOrBlank()) {
            require(obfs == "salamander" || obfs == "gecko") {
                "obfs هیستریا۲ پشتیبانی نمی‌شود: $obfs"
            }
            val maskSettings = JSONObject().put(
                "password", query["obfs-password"] ?: "")
            if (obfs == "gecko") maskSettings.put("packetSize", "512-1200")
            stream.put("finalmask", JSONObject().put("udp", JSONArray().put(
                JSONObject().put("type", "salamander")
                    .put("settings", maskSettings))))
        }
        val outbound = JSONObject()
            .put("protocol", "hysteria")
            .put("settings", JSONObject()
                .put("version", 2).put("address", host).put("port", port))
            .put("streamSettings", stream)
        outbound.put("_name", name)
        return outbound
    }

    // ---------- stream settings ----------

    private fun streamSettings(q: Map<String, String>, defaultSecurity: String): JSONObject {
        val network = (q["type"] ?: "tcp").lowercase()
        val security = (q["security"] ?: defaultSecurity).lowercase()
        val ss = JSONObject().put("network", network).put("security", security)
        when (security) {
            "tls" -> {
                val tls = JSONObject()
                q["sni"]?.takeIf { it.isNotBlank() }?.let { tls.put("serverName", it) }
                q["fp"]?.takeIf { it.isNotBlank() }?.let { tls.put("fingerprint", it) }
                q["alpn"]?.takeIf { it.isNotBlank() }?.let {
                    tls.put("alpn", JSONArray(it.split(",").map { s -> s.trim() }))
                }
                // Xray >= 26 removed allowInsecure (config fails to
                // load); pinning is the replacement. insecure=1 alone
                // can no longer skip verification in Xray.
                (q["pinSHA256"] ?: q["pcs"])?.takeIf { it.isNotBlank() }
                    ?.let { tls.put("pinnedPeerCertSha256", it.lowercase()) }
                q["vcn"]?.takeIf { it.isNotBlank() }
                    ?.let { tls.put("verifyPeerCertByName", it) }
                ss.put("tlsSettings", tls)
            }
            "reality" -> {
                val reality = JSONObject()
                q["sni"]?.let { reality.put("serverName", it) }
                reality.put("fingerprint", q["fp"] ?: "chrome")
                q["pbk"]?.let { reality.put("publicKey", it) }
                q["sid"]?.let { reality.put("shortId", it) }
                q["spx"]?.let { reality.put("spiderX", it) }
                ss.put("realitySettings", reality)
            }
        }
        when (network) {
            "ws" -> {
                val ws = JSONObject().put("path", q["path"] ?: "/")
                q["host"]?.takeIf { it.isNotBlank() }?.let {
                    ws.put("headers", JSONObject().put("Host", it))
                }
                ss.put("wsSettings", ws)
            }
            "grpc" -> {
                val grpc = JSONObject()
                    .put("serviceName", q["serviceName"] ?: q["path"]?.trim('/') ?: "")
                if (q["mode"] == "multi") grpc.put("multiMode", true)
                ss.put("grpcSettings", grpc)
            }
            "httpupgrade" -> {
                val hu = JSONObject().put("path", q["path"] ?: "/")
                q["host"]?.takeIf { it.isNotBlank() }?.let { hu.put("host", it) }
                ss.put("httpupgradeSettings", hu)
            }
            "xhttp", "splithttp" -> {
                ss.put("network", "xhttp")
                val xh = JSONObject().put("path", q["path"] ?: "/")
                q["host"]?.takeIf { it.isNotBlank() }?.let { xh.put("host", it) }
                q["mode"]?.takeIf { it.isNotBlank() }?.let { xh.put("mode", it) }
                ss.put("xhttpSettings", xh)
            }
            "tcp" -> {
                if (q["headerType"] == "http") {
                    val header = JSONObject().put("type", "http")
                        .put("request", JSONObject()
                            .put("path", JSONArray().put(q["path"] ?: "/"))
                            .put("headers", JSONObject().put(
                                "Host", JSONArray().put(q["host"] ?: "")
                            )))
                    ss.put("tcpSettings", JSONObject().put("header", header))
                }
            }
        }
        return ss
    }

    // ---------- helpers ----------

    private data class ParsedUrl(
        val userInfo: String,
        val host: String,
        val port: Int,
        val query: Map<String, String>,
        val name: String,
    )

    private fun parseUrl(rest: String): ParsedUrl {
        var s = rest
        var name = ""
        if ('#' in s) {
            name = urlDecode(s.substringAfter('#'))
            s = s.substringBefore('#')
        }
        var query = emptyMap<String, String>()
        if ('?' in s) {
            query = s.substringAfter('?').split('&').filter { it.isNotBlank() }
                .associate {
                    urlDecode(it.substringBefore('=')) to
                        urlDecode(it.substringAfter('=', ""))
                }
            s = s.substringBefore('?')
        }
        val userInfo = urlDecode(s.substringBeforeLast('@'))
        val hostPort = s.substringAfterLast('@').substringBefore('/')
        val (host, port) = splitHostPort(hostPort)
        return ParsedUrl(userInfo, host, port, query, name)
    }

    private fun splitHostPort(hostPort: String): Pair<String, Int> {
        val hp = hostPort.trim()
        return if (hp.startsWith("[")) {
            val host = hp.substringAfter('[').substringBefore(']')
            val port = hp.substringAfter("]:").toInt()
            host to port
        } else {
            hp.substringBeforeLast(':') to hp.substringAfterLast(':').toInt()
        }
    }

    private fun urlDecode(s: String): String =
        runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    // Pure-Kotlin Base64 decoder: java.util.Base64 needs API 26+, but the
    // app now supports Android 7 (API 24) for old armeabi-v7a phones, and
    // android.util.Base64 is unavailable in JVM unit tests.
    private fun b64Decode(s: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val cleaned = s.trim().replace('-', '+').replace('_', '/')
            .filter { it in alphabet || it == '=' }
        val out = ArrayList<Byte>(cleaned.length * 3 / 4 + 3)
        var buffer = 0
        var bits = 0
        for (c in cleaned) {
            if (c == '=') break
            buffer = (buffer shl 6) or alphabet.indexOf(c)
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.add((buffer shr bits).toByte())
            }
        }
        return ByteArray(out.size) { out[it] }
    }
}
