# DualRoute

Local-only Android app that routes traffic from **all installed apps** through **Wi-Fi** or **Mobile Data (SIM)** based on per-domain rules, using a local `VpnService` — no root, no external VPN server, no subscription, no telemetry.

## How it works (short version)
- Android creates a local VPN interface; DualRoute reads IP packets from the TUN.
- For every new TCP/UDP flow it identifies the destination domain using intercepted DNS (A/AAAA, TTL cache, CNAME support) and passive TLS ClientHello SNI (no decryption).
- It matches the domain against local Room rules (`Exact`, `Domain + subdomains`, `Wildcard`, `Default`).
- It creates an outbound socket, calls `VpnService.protect()` **before** `Network.bindSocket()`, so the connection explicitly exits through the selected Wi-Fi or cellular `Network` and can never loop back into the VPN or leak through the other interface.
- IPv4 and IPv6 are both handled; return packets are written back to the TUN.

Full details: [ARCHITECTURE.md](ARCHITECTURE.md).

## Requirements
- Android 8.0+ (API 26), target SDK 36.
- Java 17+ / Android Studio with Android SDK platform 36 (Gradle 9.6 wrapper included).
- A device with both Wi-Fi and cellular data available simultaneously for dual-network routing (device/OEM dependent).

## Build & Install
```bash
# From project root
./gradlew :app:assembleDebug
# APK:
# app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
A prebuilt debug APK is included at `app/build/outputs/apk/debug/app-debug.apk`.

Run tests:
```bash
./gradlew :app:testDebugUnitTest            # JVM unit + forwarding integration tests
./gradlew :app:assembleDebugAndroidTest     # instrumented test APK (requires device)
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -m \
  com.freeutils.dualroute.test/androidx.test.runner.AndroidJUnitRunner
```
> Note: `gradle.properties` sets `android.disallowKotlinSourceSets=false` because AGP 9.x has built-in Kotlin and KSP adds generated source sets.

## First-time setup
1. Install the APK and open DualRoute.
2. Add rules, e.g. `youtube.com → Wi-Fi`, `instagram.com → Mobile Data`.
3. Tap **Start routing**; Android asks for VPN consent (required, cannot be bypassed).
4. Grant notification permission so the persistent foreground notification is visible.
5. In Android Settings → Apps → DualRoute → Battery, set **Unrestricted** / disable battery optimization for reliable background operation.
6. Configure default network, fallback policy, DNS resolver, strict unknown mode, and IPv6 forwarding in **Settings**.

## UI screens
- **Dashboard**: VPN status (only active when TUN + forwarding engine actually run), Wi-Fi/cellular availability, default network, active connections, bytes routed via Wi-Fi/mobile, Start/Stop.
- **Rules**: list, search, enable/disable, edit, delete.
- **Add/Edit Rule**: hostname validation (rejects URLs/paths/malformed domains), match mode, network, enabled flag.
- **Live Connections**: observed flows with domain (or "Unknown domain"), destination IP/port, protocol, selected network, state, bytes transferred, classification source (`DNS`, `SNI`, `CACHE`, `UNKNOWN`).
- **Settings**: default network, fallback policy (`Fallback to default`, `Block`, `Retry until available`), strict unknown traffic, DNS resolver (`Network-provided`, Cloudflare, Google), IPv6 forwarding, local connection logging + clear log, battery guidance.

## Library evaluation summary
Evaluated `hev-socks5-tunnel`/`tun2socks`, `badvpn`/`zdtun`, app-level HTTP/SOCKS proxies, and an embedded Kotlin userspace forwarder. Native SOCKS-based tunnels lack direct per-connection `android.net.Network` binding and require NDK/bundled binaries with varying licenses; app-level proxies are not system-wide. Selected an auditable embedded Kotlin forwarder behind a `NetworkBinder` abstraction so the engine can be swapped later without changing routing/UI. See [ARCHITECTURE.md](ARCHITECTURE.md) for the full comparison matrix.

## Automated test coverage
- **Unit tests** (`app/src/test`): domain validation/normalization, exact/wildcard/parent precedence, unrelated-domain isolation, fallback policies, strict mode, DNS A/AAAA query+response parsing, DNS cache TTL, IPv4/IPv6 packet parse/build round-trips and checksums, extension header handling/fragment drop, TLS SNI parsing, connection tracking.
- **Forwarding integration tests** (`ForwardingIntegrationTest`, JVM): real `TcpForwarder`/`UdpForwarder` against local loopback TCP/UDP echo servers, verifying SYN-ACK/data forwarding, per-flow rule network selection, flow accounting, DNS query forwarding, DNS response interception and cache population.
- **Instrumented tests** (`app/src/androidTest`): Room persistence/uniqueness, Android `VpnService.prepare` state, `NetworkManager` discovery and socket binding, VPN start/stop lifecycle when consent is already granted.

## Real-device test procedure
Use a physical Android device with an active SIM data plan and Wi-Fi. Verify before each test:
1. Both Wi-Fi and cellular show **Available** on the Dashboard (if cellular shows unavailable, check that mobile data is enabled and the device/OEM supports concurrent Wi-Fi + cellular; some carriers/ROMs disable Wi-Fi when cellular is active).
2. Rules are saved and enabled; default network is set (e.g., Wi-Fi); fallback policy chosen.

Then:
| # | Test | How to verify |
|---|---|---|
| 1 | Both networks remain available | Dashboard indicators; `adb shell dumpsys connectivity` shows Wi-Fi + cellular networks |
| 2 | `youtube.com → Wi-Fi` | Add rule, start VPN, open YouTube/Chrome; Live Connections shows `youtube.com` → Wi-Fi |
| 3 | `instagram.com → Mobile Data` | Add rule, open Instagram; Live Connections shows `instagram.com` → Mobile Data |
| 4 | Unmatched domains use default | Visit an unmatched site; classification/status shows default network |
| 5 | Works across apps | Repeat in Chrome, Firefox, and other installed apps |
| 6 | HTTPS works without cert errors | Load `https://example.com`, `https://youtube.com`; no TLS errors; no custom CA installed |
| 7 | DNS cache does not misroute | Clear browser DNS/cache, reload, confirm consistent rule matching |
| 8 | Network loss follows fallback | Turn off mobile data while `instagram.com → Mobile Data`; confirm `FALLBACK_TO_DEFAULT` / `BLOCK` / `RETRY` behavior |
| 9 | IPv6 does not bypass VPN | Visit `https://test-ipv6.com` or `ipv6.google.com`; confirm flow appears with IPv6 destination inside VPN; toggle IPv6 forwarding off and confirm failure (not bypass) |
| 10 | No egress leak | Compare public IP from `https://api.ipify.org` (or `https://ifconfig.me`) on Wi-Fi-only vs Mobile-only rules with packet capture / router logs on controlled networks |

For rigorous egress verification, run `adb logcat | grep DualRouteVpn` alongside a controlled-network packet capture (e.g., tcpdump on the Wi-Fi gateway and cellular gateway) and compare source IPs for each domain's connections.

## What the app can and cannot identify
- **Can**: DNS query names (ordinary UDP/TCP port 53 DNS), cached domain→IP (A/AAAA with TTL), TLS ClientHello SNI (when not encrypted), destination IP/port/protocol.
- **Cannot**: HTTPS URL paths, HTTP headers/bodies, credentials; domains hidden by DNS-over-HTTPS, DNS-over-TLS, Encrypted ClientHello (ECH), IP-literal connections, or apps with pinned/custom transports. In those cases the default/strict policy applies rather than guessing.
- **No interception of HTTPS content**: end-to-end encryption is preserved.

## Known limitations
- The TCP forwarder is a **conservative userspace bridge**, not a full RFC-compliant TCP/IP stack. IP fragmentation/reassembly, TCP retransmission/reordering, window scaling, selective ACK, and PMTU discovery are not fully implemented. On lossy/congested links some connections may stall; replacing the forwarders with a vetted native stack behind `NetworkBinder` is the production-hardening path.
- ICMP is dropped inside the TUN (not forwarded, never leaked).
- SNI seen after a TCP connection is established is used for classification and cached for *future* flows; the existing TCP connection is never switched networks mid-flight.
- DNS resolver setting takes effect on VPN restart; changing `Fallback`/`Strict`/`IPv6` takes effect immediately for new flows.
- Simultaneous Wi-Fi + cellular availability depends on device, radio, carrier, and OEM behavior. Dual-SIM is handled through Android `Network` objects; explicit SIM-slot selection is not exposed.
- VPN re-authorization is required if Android revokes the VPN (e.g., another VPN app takes over).
- Battery optimization/kill-on-request by OEMs can stop the foreground service; disable optimization for reliability.

## Security & privacy notes
- All rules/logs stay on-device. No analytics, crash reporting, or remote endpoints.
- `protect()` is called before `bindSocket()` for every forwarded socket; own app is excluded from the TUN to prevent loops.
- Malformed/fragmented packets are dropped; packet lengths and protocol headers are validated.
- Debug builds are unsigned (debug key); release signing is not configured.
