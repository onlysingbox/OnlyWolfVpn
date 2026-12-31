package ir.onlywolf.vpn

import ir.onlywolf.vpn.core.ProfileParser
import ir.onlywolf.vpn.core.XrayConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ProfileParserTest {

    @Test
    fun vlessReality() {
        val p = ProfileParser.parse(
            "vless://11111111-2222-3333-4444-555555555555@example.com:443" +
                "?security=reality&sni=www.microsoft.com&fp=chrome&pbk=PUBKEY&sid=ab12" +
                "&flow=xtls-rprx-vision&type=tcp#MyServer"
        )
        assertEquals("MyServer", p.name)
        val o = JSONObject(p.outboundJson)
        assertEquals("vless", o.getString("protocol"))
        val reality = o.getJSONObject("streamSettings").getJSONObject("realitySettings")
        assertEquals("PUBKEY", reality.getString("publicKey"))
        assertEquals("ab12", reality.getString("shortId"))
    }

    @Test
    fun trojanWsTls() {
        val p = ProfileParser.parse(
            "trojan://secret@host.example:8443?type=ws&path=%2Fws&host=cdn.example&sni=host.example#T1"
        )
        val o = JSONObject(p.outboundJson)
        assertEquals("trojan", o.getString("protocol"))
        val ss = o.getJSONObject("streamSettings")
        assertEquals("tls", ss.getString("security"))
        assertEquals("/ws", ss.getJSONObject("wsSettings").getString("path"))
    }

    @Test
    fun vmessBase64() {
        val json = """{"v":"2","ps":"VM1","add":"1.2.3.4","port":"443","id":"11111111-2222-3333-4444-555555555555","aid":"0","scy":"auto","net":"ws","type":"none","host":"h.example","path":"/p","tls":"tls","sni":"h.example"}"""
        val link = "vmess://" + Base64.getEncoder().encodeToString(json.toByteArray())
        val p = ProfileParser.parse(link)
        assertEquals("VM1", p.name)
        val o = JSONObject(p.outboundJson)
        assertEquals("vmess", o.getString("protocol"))
        assertEquals("ws", o.getJSONObject("streamSettings").getString("network"))
    }

    @Test
    fun shadowsocksSip002() {
        val userInfo = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("aes-256-gcm:mypass".toByteArray())
        val p = ProfileParser.parse("ss://$userInfo@5.6.7.8:8388#SS1")
        val o = JSONObject(p.outboundJson)
        val server = o.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("aes-256-gcm", server.getString("method"))
        assertEquals(8388, server.getInt("port"))
    }

    @Test
    fun bulkAddMixedAndDuplicates() {
        val v = "vless://11111111-2222-3333-4444-555555555555@example.com:443?security=tls#A"
        val t = "trojan://secret@host.example:8443?type=ws#T1"
        val bulk = ProfileParser.parseMany("$v\n$t $v\nvless://broken")
        assertEquals(2, bulk.profiles.size)
        assertEquals(1, bulk.duplicates)
        assertEquals(1, bulk.errors.size)
    }

    @Test
    fun xrayConfigDialerProxy() {
        val p = ProfileParser.parse(
            "vless://11111111-2222-3333-4444-555555555555@example.com:443?security=tls#X"
        )
        val config = JSONObject(XrayConfig.build(p.outboundJson))
        val outbounds = config.getJSONArray("outbounds")
        val proxy = outbounds.getJSONObject(0)
        assertEquals(
            "aether",
            proxy.getJSONObject("streamSettings").getJSONObject("sockopt")
                .getString("dialerProxy")
        )
        assertTrue(outbounds.length() >= 3)
    }

    @Test
    fun hysteria2Salamander() {
        val p = ProfileParser.parse(
            "hysteria2://mypass@example.com:443?sni=cdn.example&insecure=1" +
                "&obfs=salamander&obfs-password=obfspw#HY2-1"
        )
        assertEquals("HY2-1", p.name)
        assertEquals("hysteria2", p.protocol)
        val o = JSONObject(p.outboundJson)
        assertEquals("hysteria", o.getString("protocol"))
        assertEquals(2, o.getJSONObject("settings").getInt("version"))
        val ss = o.getJSONObject("streamSettings")
        assertEquals("hysteria", ss.getString("network"))
        assertEquals("mypass",
            ss.getJSONObject("hysteriaSettings").getString("auth"))
        assertEquals("cdn.example",
            ss.getJSONObject("tlsSettings").getString("serverName"))
        // allowInsecure was removed in Xray >= 26 and must not be emitted
        assertTrue(!ss.getJSONObject("tlsSettings").has("allowInsecure"))
        val mask = ss.getJSONObject("finalmask").getJSONArray("udp")
            .getJSONObject(0)
        assertEquals("salamander", mask.getString("type"))
        assertEquals("obfspw",
            mask.getJSONObject("settings").getString("password"))
        // dialerProxy through first hop is injected by XrayConfig
        val config = JSONObject(XrayConfig.build(p.outboundJson))
        val proxy = config.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("aether", proxy.getJSONObject("streamSettings")
            .getJSONObject("sockopt").getString("dialerProxy"))
    }

    @Test
    fun hy2AliasDefaultPortAndBulk() {
        val bulk = ProfileParser.parseMany(
            "hy2://pass@host.example?sni=host.example#A\n" +
            "vless://11111111-2222-3333-4444-555555555555@example.com:443?security=tls#B"
        )
        assertEquals(2, bulk.profiles.size)
        val o = JSONObject(bulk.profiles[0].outboundJson)
        assertEquals(443, o.getJSONObject("settings").getInt("port"))
    }
}

class WireGuardOpenVpnTest {
    @Test
    fun wireGuardConf() {
        val conf = """
            [Interface]
            PrivateKey = AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=
            Address = 10.2.0.2/32
            DNS = 1.1.1.1
            [Peer]
            PublicKey = AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=
            Endpoint = wg.example.com:51820
            AllowedIPs = 0.0.0.0/0, ::/0
            PersistentKeepalive = 25
        """.trimIndent()
        val outbound = ir.onlywolf.vpn.core.WireGuardConfig.parseConf(conf)
        assertEquals("wireguard", outbound.getString("protocol"))
        val (host, port) = ir.onlywolf.vpn.core.WireGuardConfig
            .endpointOf(outbound.toString())
        assertEquals("wg.example.com", host)
        assertEquals(51820, port)
        val relayed = JSONObject(ir.onlywolf.vpn.core.WireGuardConfig
            .withRelayEndpoint(outbound.toString(), 19000))
        assertEquals("127.0.0.1:19000", relayed.getJSONObject("settings")
            .getJSONArray("peers").getJSONObject(0).getString("endpoint"))
        // MTU clamped for MASQUE hop; no dialerProxy on WG outbound
        assertEquals(1280, outbound.getJSONObject("settings").getInt("mtu"))
        val full = JSONObject(XrayConfig.build(relayed.toString()))
        val proxy = full.getJSONArray("outbounds").getJSONObject(0)
        assertTrue(!proxy.has("streamSettings"))
    }

    @Test
    fun openVpnUdpOnlyRejectedTcpRewritten() {
        val udp = "client\nproto udp\nremote vpn.example.com 1194\n"
        assertTrue(ir.onlywolf.vpn.core.OpenVpnConfig.validate(udp) != null)
        val tcp = "client\nproto tcp-client\nremote vpn.example.com 443\n" +
            "auth-user-pass\n<ca>\nCERT\n</ca>\n"
        assertEquals(null, ir.onlywolf.vpn.core.OpenVpnConfig.validate(tcp))
        val rewritten = ir.onlywolf.vpn.core.OpenVpnConfig
            .rewrite(tcp, 1819, "user1", "pass1")
        // OpenVPN3 ignores socks-proxy; chaining must use http-proxy
        assertTrue(rewritten.contains("http-proxy 127.0.0.1 1819"))
        assertTrue(!rewritten.contains("socks-proxy"))
        assertTrue(rewritten.contains("<auth-user-pass>"))
        assertTrue(rewritten.contains("CERT"))
    }
}
