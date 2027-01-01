package ir.onlywolf.vpn.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * WireGuard .conf -> Xray wireguard outbound.
 *
 * Xray's wireguard outbound dials UDP directly and ignores
 * dialerProxy, so the service rewrites the peer endpoint to a local
 * [UdpSocksRelay] that forwards through the first-hop SOCKS5. The
 * original endpoint stays in the stored outbound; only the runtime
 * copy is rewritten.
 */
object WireGuardConfig {

    fun parseConf(text: String): JSONObject {
        var section = ""
        val iface = mutableMapOf<String, String>()
        val peers = mutableListOf<MutableMap<String, String>>()
        var peer: MutableMap<String, String>? = null
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore('#').substringBefore(';').trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.trim('[', ']').trim().lowercase()
                if (section == "peer") {
                    peer = mutableMapOf()
                    peers.add(peer)
                }
                continue
            }
            val key = line.substringBefore('=').trim().lowercase()
            val value = line.substringAfter('=', "").trim()
            if (key.isEmpty() || value.isEmpty()) continue
            when (section) {
                "interface" -> iface[key] = value
                "peer" -> peer?.put(key, value)
            }
        }
        val privateKey = iface["privatekey"]
            ?: throw IllegalArgumentException("فایل وایرگارد PrivateKey ندارد")
        if (peers.isEmpty()) throw IllegalArgumentException("فایل وایرگارد [Peer] ندارد")
        val addresses = (iface["address"] ?: "10.0.0.2/32")
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val settings = JSONObject()
            .put("secretKey", privateKey)
            .put("address", JSONArray(addresses))
            .put("noKernelTun", true)
        // Clamp MTU: full-size WG datagrams fragment/drop inside the
        // MASQUE first hop and the handshake/data plane stalls.
        // 1200: WG datagram + SOCKS5 UDP header inside MASQUE must
        // stay under the first hop's datagram size, else silent drops.
        settings.put("mtu", minOf(iface["mtu"]?.toIntOrNull() ?: 1200, 1200))
        val peerArray = JSONArray()
        for (p in peers) {
            val publicKey = p["publickey"]
                ?: throw IllegalArgumentException("پیر وایرگارد PublicKey ندارد")
            val endpoint = p["endpoint"]
                ?: throw IllegalArgumentException("پیر وایرگارد Endpoint ندارد")
            val peerJson = JSONObject()
                .put("publicKey", publicKey)
                .put("endpoint", endpoint)
                .put("allowedIPs", JSONArray(listOf("0.0.0.0/0", "::/0")))
                // Full-tunnel output: a split AllowedIPs from the file
                // would leave the probe/apps outside the WG peer.
            p["presharedkey"]?.let { peerJson.put("preSharedKey", it) }
            // Through Aether/proxy NAT the UDP mapping dies when idle;
            // a conf with 0/absent/>15 keepalive goes stale and drops.
            val ka = p["persistentkeepalive"]?.toIntOrNull() ?: 15
            peerJson.put("keepAlive", if (ka in 1..15) ka else 15)
            peerArray.put(peerJson)
        }
        settings.put("peers", peerArray)
        return JSONObject()
            .put("protocol", "wireguard")
            .put("settings", settings)
    }

    /** First peer endpoint host:port of a stored outbound. */
    fun endpointOf(outboundJson: String): Pair<String, Int> {
        val endpoint = JSONObject(outboundJson)
            .getJSONObject("settings").getJSONArray("peers")
            .getJSONObject(0).getString("endpoint")
        return if (endpoint.startsWith("[")) {
            endpoint.substringAfter('[').substringBefore(']') to
                endpoint.substringAfter("]:").toInt()
        } else {
            endpoint.substringBeforeLast(':') to
                endpoint.substringAfterLast(':').toInt()
        }
    }

    /** Runtime copy with the peer endpoint pointed at the local relay. */
    fun withRelayEndpoint(outboundJson: String, relayPort: Int): String {
        val outbound = JSONObject(outboundJson)
        val settings = outbound.getJSONObject("settings")
        // Enforce on already-stored configs too (they are not reparsed).
        settings.put("mtu", minOf(settings.optInt("mtu", 1200), 1200))
        val peers = settings.getJSONArray("peers")
        for (i in 0 until peers.length()) {
            val peer = peers.getJSONObject(i)
            peer.put("endpoint", "127.0.0.1:$relayPort")
            val ka = peer.optInt("keepAlive", 15)
            if (ka !in 1..15) peer.put("keepAlive", 15)
        }
        return outbound.toString()
    }
}
