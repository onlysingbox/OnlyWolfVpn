import Foundation

public enum AetherProtocol: String, Codable, CaseIterable {
    case auto, masque, wireguard, gool, goolClassic
}
public enum MasqueTransport: String, Codable, CaseIterable {
    case nothing, h2, h3
}
public struct WolfSettings: Codable {
    public var proto: AetherProtocol = .auto
    public var transport: MasqueTransport = .h3
    public var sni: String = ""
    public var fragment: Bool = true
    public var profileLink: String = ""
    public init() {}
}
public enum SharedStore {
    public static let groupID = "group.ir.onlywolf.vpn"
    public static var defaults: UserDefaults {
        UserDefaults(suiteName: groupID) ?? .standard
    }
    public static func save(_ s: WolfSettings) {
        if let data = try? JSONEncoder().encode(s) {
            defaults.set(data, forKey: "settings")
        }
    }
    public static func load() -> WolfSettings {
        guard let data = defaults.data(forKey: "settings"),
              let s = try? JSONDecoder().decode(WolfSettings.self, from: data)
        else { return WolfSettings() }
        return s
    }
    public static func appendLog(_ line: String) {
        var logs = defaults.stringArray(forKey: "logs") ?? []
        logs.append(line)
        if logs.count > 500 { logs.removeFirst(logs.count - 500) }
        defaults.set(logs, forKey: "logs")
    }
    public static var logs: [String] { defaults.stringArray(forKey: "logs") ?? [] }
}
