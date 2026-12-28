import NetworkExtension

/// Order: Aether first + traffic probe -> Xray (dialerProxy=aether) ->
/// network settings (tunnel) last. Cores are libraries in this process;
/// iOS forbids subprocesses and caps extension memory at ~50 MB.
final class PacketTunnelProvider: NEPacketTunnelProvider {
    override func startTunnel(options: [String: NSObject]?,
                              completionHandler: @escaping (Error?) -> Void) {
        let settings = SharedStore.load()
        SharedStore.appendLog("[System] starting Aether (\(settings.proto.rawValue))")
        // 1) AetherCore.start(settings) — Rust staticlib C FFI
        //    (aether/src/ffi.rs), SOCKS5 on 127.0.0.1:1819.
        // 2) Traffic probe through SOCKS5; abort if it fails.
        // 3) XrayCore.start(json: XrayConfigBuilder.build(...))
        //    — LibXray.xcframework, dialerProxy=aether.
        // 4) Tunnel last:
        let net = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "198.18.0.1")
        let ipv4 = NEIPv4Settings(addresses: ["198.18.0.1"],
                                  subnetMasks: ["255.255.255.0"])
        ipv4.includedRoutes = [NEIPv4Route.default()]
        net.ipv4Settings = ipv4
        net.dnsSettings = NEDNSSettings(servers: ["1.1.1.1"])
        net.mtu = 1500
        setTunnelNetworkSettings(net) { error in
            SharedStore.appendLog(error == nil ? "[System] tunnel up"
                                               : "[System] error: \(error!)")
            completionHandler(error)
        }
    }
    override func stopTunnel(with reason: NEProviderStopReason,
                             completionHandler: @escaping () -> Void) {
        SharedStore.appendLog("[System] stopping")
        completionHandler()
    }
}
