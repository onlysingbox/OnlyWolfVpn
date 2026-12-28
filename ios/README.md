# OnlyWolfVpn iOS

SwiftUI app + PacketTunnel NetworkExtension. Same order as Android:
Aether first (traffic-tested) -> Xray via Aether SOCKS5 dialerProxy -> tunnel last.

## Signing reality (checked 2026-12-28)
- Free Apple ID / AltStore personal team CANNOT provision the
  `packet-tunnel-provider` Network Extension entitlement. The app installs,
  but the system VPN tunnel cannot run. No workaround on iOS.
- Working routes: paid Apple Developer Program ($99/yr) signing, or
  TrollStore on supported iOS versions (preserves entitlements).
- PacketTunnel memory limit ~50 MB: cores run as libraries in the
  extension process (no subprocesses): Aether Rust staticlib (C FFI in
  aether/src/ffi.rs) + libXray XCFramework (XTLS/libXray).

## Build
GitHub Actions macOS workflow in `build-ios.yml` — copy it to
`.github/workflows/build-ios.yml` in the repo (Muse cannot push workflows).
It builds Aether for aarch64-apple-ios, fetches LibXray.xcframework,
generates the Xcode project with XcodeGen, and packages an unsigned IPA
artifact for AltStore/TrollStore/paid signing.
