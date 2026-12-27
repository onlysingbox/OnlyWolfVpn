# OnlyWolfVpn — Architecture

## Connection chain

```
┌─────────────┐   TUN fd   ┌──────────────────┐  SOCKS5   ┌────────────┐
│ Android apps│ ─────────► │ hev-socks5-tunnel│ ────────► │ Xray-core  │
└─────────────┘            │   (tun2socks)    │ 127.0.0.1 │ inbound    │
                           └──────────────────┘   :10808  └─────┬──────┘
                                                                │ outbound
                                              dialerProxy       │ (VLESS/VMess/
                                       ┌──────────────────┐     │  Trojan/SS)
                                       │   Aether core    │ ◄───┘
                                       │ SOCKS5 127.0.0.1 │
                                       │       :1819      │
                                       └────────┬─────────┘
                                                │ MASQUE/WARP
                                                ▼
                                        user's Xray server ──► internet
```

All three cores run under one foreground `VpnService`:

- **Aether** and **Xray-core** are child processes (binaries shipped as
  `jniLibs/arm64-v8a/libaether.so` / `libxray.so`, extracted to real files via
  `extractNativeLibs=true`, executed from `nativeLibraryDir`).
- **hev-socks5-tunnel** is a JNI library (`libhev-socks5-tunnel.so`) running
  in-process; it receives the TUN file descriptor directly
  (`TProxyStartService(configPath, fd)`).

## Connection sequence (enforced state machine)

States: `Idle → StartingAether → StartingXray → StartingTun → Connected`,
plus `Error(stage, message)` and `KilledSwitch` (see below). A stage only
advances on a **real traffic test**, never on process spawn alone:

1. **Aether**: spawn `libaether.so --masque --turbo -4 --bind 127.0.0.1:1819`
   with cwd/`HOME` set to `filesDir/aether`. Poll until a SOCKS5 request to
   `https://www.cloudflare.com/cdn-cgi/trace` succeeds (timeout + retries,
   progress logged). If the process dies or the deadline passes → `Error`.
2. **Xray**: generate `config.json` in `filesDir/xray`:
   - SOCKS inbound `127.0.0.1:10808` (UDP enabled),
   - a `socks` outbound tagged `aether` → `127.0.0.1:1819`,
   - the user's profile outbound tagged `proxy` with
     `streamSettings.sockopt.dialerProxy = "aether"`, so the server
     connection is dialed **through Aether, never directly**,
   - a `blackhole` outbound tagged `block`; routing sends everything else
     to `proxy` (no geo files needed).
   Spawn `libxray.so run -c config.json`, then poll a real request through
   `127.0.0.1:10808` until it succeeds.
3. **TUN**: `VpnService.Builder` — address `172.19.0.1/30`, route `0.0.0.0/0`
   and `::/0` (IPv6 leak block), DNS `1.1.1.1`, MTU 8500,
   `addDisallowedApplication(own package)` (loop prevention, below).
   `establish()`, hand the fd to hev with a generated YAML config pointing at
   Xray's SOCKS inbound. Only now is the state `Connected`.

Disconnect tears down in reverse: hev stop → close TUN → kill Xray → kill Aether.

## Loop prevention

The app's own package is excluded from the VPN
(`addDisallowedApplication(packageName)`), so the Aether/Xray child processes
(which run under the app uid) dial the real network directly and never loop
into the TUN. All other apps' traffic goes through the TUN. This is the
standard pattern for process-based cores; the trade-off is that the app
itself (including its ping test, which explicitly uses the SOCKS inbound) is
not tunneled.

## Kill switch

While `Connected`, a supervisor watches both child processes (exit callback +
periodic SOCKS health probe). If Aether or Xray dies:

- the TUN interface is **kept established** (routes stay in place),
- hev is stopped, so packets entering the TUN are dropped/blackholed,
- state becomes `KilledSwitch` with an error notification,
- the user chooses **Reconnect** (full sequence again) or **Disconnect**
  (only then is the TUN closed and direct internet restored).

Traffic therefore never silently falls back to the direct connection.
Caveat: if the whole app process is killed by the system, Android removes
the VPN — no app can prevent that without device-owner always-on VPN.

## IPv6

The tunnel path is IPv4 (Aether runs with `-4`). `::/0` is still routed into
the TUN so IPv6 traffic cannot leak around the VPN; hev accepts the packets
but Xray/Aether will not carry IPv6 destinations, so IPv6-only destinations
effectively fail instead of leaking. Documented limitation.

## Profiles

Share links (`vless://`, `vmess://`, `trojan://`, `ss://`) are parsed into
Xray outbound JSON (transports: tcp/ws/grpc/httpupgrade/xhttp; security:
none/tls/reality with sni/fp/pbk/sid/flow; SS SIP002 + legacy base64; VMess
base64 JSON). Profiles are stored locally only (DataStore). No server config
is ever committed to this repo.

## Native core sourcing (pinned, CI-fetched)

Binaries are never committed (snapshot pushes are UTF-8 only). CI fetches:

| Core | Pin | How |
|---|---|---|
| Aether | release `v2.5.0`, asset `aether-android-arm64.tar.gz` | download + verify published `.sha256`, install binary as `libaether.so` |
| Xray-core | release `v26.11.9`, asset `Xray-android-arm64-v8a.zip` | download, install `xray` as `libxray.so`. Pinned before v26.12.22, which removed the nested `vnext`/`servers` outbound format this app generates; upgrading requires config-format migration. |
| hev-socks5-tunnel | commit `b6a06542a08ab274074513228b8cb59bb03411eb` | clone `--recursive`, checkout pin, `ndk-build` arm64-v8a with `-DPKGNAME=ir/onlywolf/vpn/service`, install `libhev-socks5-tunnel.so` |

GeoIP/GeoSite files are intentionally not bundled: routing rules need none.

## Build / CI

- Kotlin + Jetpack Compose, `compileSdk/targetSdk 35`, `minSdk 26`,
  `abiFilters = arm64-v8a` only.
- `gradle-wrapper.jar` is binary and cannot be committed through the
  snapshot-push path, so CI bootstraps Gradle with
  `gradle/actions/setup-gradle` and calls `gradle` directly.
- Every push to `main` builds a release APK (debug-signed; no signing
  secrets exist) and publishes a GitHub Release with a unique tag
  (`v0.1.<run_number>`) with the APK attached.

## Licenses

| Component | License |
|---|---|
| OnlyWolfVpn (this repo) | AGPL-3.0-or-later |
| Aether (CluvexStudio) | AGPL-3.0 |
| Xray-core (XTLS) | MPL-2.0 |
| hev-socks5-tunnel (heiher) | MIT |

Because the distributed APK bundles the AGPL-3.0 Aether binary, this repo is
licensed AGPL-3.0-or-later and the full corresponding source of every bundled
core is available from its upstream repository at the pinned version above.

## Known limitations / unverified

- Not yet tested on a physical device; Aether gateway scanning depends on
  the carrier/filtering environment.
- IPv6 destinations are blocked, not tunneled (see above).
- APK is debug-signed.
- Xray config format is the pre-v26.12.22 nested format (see pin note).
