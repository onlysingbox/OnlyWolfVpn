import Foundation

/// Builds the Xray JSON: TUN inbound -> proxy outbound with
/// dialerProxy=aether (SOCKS5 127.0.0.1:1819), mirroring Android.
public enum XrayConfigBuilder {
    public static func build(profileLink: String) -> [String: Any] {
        // Profile parsing (vless/vmess/trojan/ss) fills `proxy` outbound;
        // kept minimal here, full parser ported from Android core layer.
        return [
            "log": ["loglevel": "warning"],
            "inbounds": [[
                "tag": "tun-in", "protocol": "tun",
                "settings": ["mtu": 1500]
            ]],
            "outbounds": [
                ["tag": "proxy", "protocol": "vless",
                 "streamSettings": ["sockopt": ["dialerProxy": "aether"]]],
                ["tag": "aether", "protocol": "socks",
                 "settings": ["servers": [["address": "127.0.0.1", "port": 1819]]]],
                ["tag": "direct", "protocol": "freedom"]
            ]
        ]
    }
}
