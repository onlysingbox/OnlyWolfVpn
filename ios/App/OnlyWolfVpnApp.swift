import SwiftUI
import NetworkExtension

@main
struct OnlyWolfVpnApp: App {
    var body: some Scene { WindowGroup { ContentView() } }
}

struct ContentView: View {
    @State private var settings = SharedStore.load()
    @State private var status = "Disconnected"
    @State private var showSettings = false
    @State private var showLogs = false

    var body: some View {
        NavigationStack {
            VStack(spacing: 24) {
                Text("OnlyWolf VPN").font(.largeTitle.bold())
                Button(status == "Connected" ? "DISCONNECT" : "CONNECT") {
                    toggle()
                }
                .font(.title2.bold())
                .frame(width: 180, height: 180)
                .background(Circle().fill(status == "Connected" ? Color.green : Color.blue))
                .foregroundColor(.white)
                Text("Aether: \(settings.proto.rawValue)  •  Xray: via Aether")
                    .font(.footnote).foregroundColor(.secondary)
                TextField("Paste VLESS / VMess / Trojan / SS config",
                          text: $settings.profileLink, axis: .vertical)
                    .textFieldStyle(.roundedBorder)
                    .onChange(of: settings.profileLink) { _ in SharedStore.save(settings) }
                HStack {
                    Button("Logs") { showLogs = true }
                    Spacer()
                    Button("Settings") { showSettings = true }
                }
            }
            .padding()
            .sheet(isPresented: $showSettings) { SettingsView(settings: $settings) }
            .sheet(isPresented: $showLogs) {
                List(SharedStore.logs, id: \.self) { Text($0).font(.caption.monospaced()) }
            }
        }
    }

    private func toggle() {
        SharedStore.save(settings)
        let manager = NETunnelProviderManager()
        let proto = NETunnelProviderProtocol()
        proto.providerBundleIdentifier = "ir.onlywolf.vpn.tunnel"
        proto.serverAddress = "OnlyWolfVpn"
        manager.protocolConfiguration = proto
        manager.localizedDescription = "OnlyWolfVpn"
        manager.isEnabled = true
        manager.saveToPreferences { error in
            if let error { status = "Error: \(error.localizedDescription)"; return }
            manager.loadFromPreferences { _ in
                do {
                    if status == "Connected" {
                        manager.connection.stopVPNTunnel(); status = "Disconnected"
                    } else {
                        try manager.connection.startVPNTunnel(); status = "Connected"
                    }
                } catch { status = "Error: \(error.localizedDescription)" }
            }
        }
    }
}

struct SettingsView: View {
    @Binding var settings: WolfSettings
    var body: some View {
        Form {
            Picker("Protocol", selection: $settings.proto) {
                ForEach(AetherProtocol.allCases, id: \.self) { Text($0.rawValue).tag($0) }
            }
            Picker("MASQUE transport", selection: $settings.transport) {
                ForEach(MasqueTransport.allCases, id: \.self) { Text($0.rawValue.uppercased()).tag($0) }
            }
            TextField("Aether SNI (empty = www.cloudflare.com)", text: $settings.sni)
            Toggle("TLS fragmentation (H2)", isOn: $settings.fragment)
        }
        .onChange(of: settings.proto) { _ in SharedStore.save(settings) }
    }
}
