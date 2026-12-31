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
}
