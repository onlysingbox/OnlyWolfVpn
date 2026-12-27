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

    fun build(profileOutboundJson: String): String {
        val proxy = JSONObject(profileOutboundJson)
        proxy.put("tag", "proxy")
        val stream = proxy.optJSONObject("streamSettings") ?: JSONObject()
        val sockopt = stream.optJSONObject("sockopt") ?: JSONObject()
        sockopt.put("dialerProxy", "aether")
        stream.put("sockopt", sockopt)
        proxy.put("streamSettings", stream)

        val aether = JSONObject()
            .put("tag", "aether")
            .put("protocol", "socks")
            .put("settings", JSONObject().put("servers", JSONArray().put(
                JSONObject().put("address", "127.0.0.1").put("port", AETHER_SOCKS_PORT)
            )))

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
            .put("dns", JSONObject()
                .put("servers", JSONArray().put("1.1.1.1"))
                .put("queryStrategy", "UseIPv4"))
        return config.toString(2)
    }
}
