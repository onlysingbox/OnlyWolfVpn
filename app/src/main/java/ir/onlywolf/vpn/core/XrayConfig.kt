package ir.onlywolf.vpn.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the full Xray-core config. The profile outbound ("proxy") always
 * dials through the Aether SOCKS5 outbound ("aether") via dialerProxy —
 * the server connection never goes direct. No geo files are needed.
 */
object XrayConfig {
    const val SOCKS_INBOUND_PORT = 10808
    const val AETHER_SOCKS_PORT = 1819

    /**
     * [firstHopOutboundJson] is the outbound the profile dials through:
     * Aether SOCKS5 by default, or the user's first-hop HTTP/HTTPS/SOCKS5
     * proxy. Tag is forced to "aether" so dialerProxy stays the same.
     */
    fun build(profileOutboundJson: String, firstHopOutboundJson: String? = null,
              aetherPort: Int = AETHER_SOCKS_PORT): String {
        val proxy = JSONObject(profileOutboundJson)
        proxy.put("tag", "proxy")
        // WireGuard outbound dials UDP itself and must NOT get
        // dialerProxy: Xray then tries to carry its UDP peer socket
        // through the SOCKS "aether" outbound and the handshake never
        // completes. The service points the peer endpoint at a local
        // UDP relay that forwards through the first hop instead.
        if (proxy.optString("protocol") != "wireguard") {
            val stream = proxy.optJSONObject("streamSettings") ?: JSONObject()
            val sockopt = stream.optJSONObject("sockopt") ?: JSONObject()
            sockopt.put("dialerProxy", "aether")
            // Server stability: TCP keepalive so idle server
            // connections survive NAT/MASQUE idle timeouts.
            sockopt.put("tcpKeepAliveInterval", 15)
            sockopt.put("tcpKeepAliveIdle", 30)
            stream.put("sockopt", sockopt)
            proxy.put("streamSettings", stream)
        } else {
            proxy.remove("streamSettings")
        }

        val aether = if (firstHopOutboundJson != null) {
            JSONObject(firstHopOutboundJson).put("tag", "aether")
        } else {
            JSONObject()
                .put("tag", "aether")
                .put("protocol", "socks")
                .put("settings", JSONObject().put("servers", JSONArray().put(
                    JSONObject().put("address", "127.0.0.1").put("port", aetherPort)
                )))
        }

        val block = JSONObject()
            .put("tag", "block")
            .put("protocol", "blackhole")

        val inbound = JSONObject()
            .put("tag", "socks-in")
            .put("listen", "127.0.0.1")
            .put("port", SOCKS_INBOUND_PORT)
            .put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true))
            .put("sniffing", JSONObject()
                .put("enabled", true)
                .put("destOverride", JSONArray().put("http").put("tls").put("quic"))
                .put("routeOnly", false))

        val routing = JSONObject()
            .put("domainStrategy", "AsIs")
            .put("rules", JSONArray().put(
                JSONObject()
                    .put("type", "field")
                    .put("inboundTag", JSONArray().put("socks-in"))
                    .put("outboundTag", "proxy")
            ))

        val config = JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("inbounds", JSONArray().put(inbound))
            .put("outbounds", JSONArray().put(proxy).put(aether).put(block))
            .put("routing", routing)
            .put("policy", JSONObject().put("levels", JSONObject()
                .put("0", JSONObject().put("bufferSize", 1024)
                    .put("connIdle", 300))))
            .put("dns", JSONObject()
                .put("servers", JSONArray().put("1.1.1.1"))
                .put("queryStrategy", "UseIPv4"))
        return config.toString(2)
    }

    /** Proxy-only engine: local SOCKS inbound -> freedom outbound dialing
     *  through the first-hop proxy. */
    fun buildFreedom(firstHopOutboundJson: String): String {
        val freedom = JSONObject()
            .put("tag", "proxy").put("protocol", "freedom")
            .put("streamSettings", JSONObject().put("sockopt",
                JSONObject().put("dialerProxy", "aether")))
        val first = JSONObject(firstHopOutboundJson).put("tag", "aether")
        val inbound = JSONObject()
            .put("tag", "socks-in").put("listen", "127.0.0.1")
            .put("port", SOCKS_INBOUND_PORT).put("protocol", "socks")
            .put("settings", JSONObject().put("auth", "noauth").put("udp", true))
        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("inbounds", JSONArray().put(inbound))
            .put("outbounds", JSONArray().put(freedom).put(first)
                .put(JSONObject().put("tag", "block").put("protocol", "blackhole")))
            .put("routing", JSONObject().put("domainStrategy", "AsIs")
                .put("rules", JSONArray().put(JSONObject()
                    .put("type", "field")
                    .put("inboundTag", JSONArray().put("socks-in"))
                    .put("outboundTag", "proxy"))))
            .toString(2)
    }}
