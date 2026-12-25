# DualRoute Architecture

## Overview
DualRoute is a local-only Android VPN application that routes traffic from installed apps through Wi-Fi or cellular based on user-defined domain rules. It requires no root, no external VPN server, no subscription, and no telemetry.

Traffic path:
1. `DualRouteVpnService` establishes a TUN interface via `VpnService.Builder` (IPv4 `10.88.0.2/32`, `0.0.0.0/0`; IPv6 `fd66:1:1::2/128`, `::/0`; DNS servers routed into the TUN).
2. `readLoop` reads raw IP packets from the TUN and passes them to `PacketParser` (IPv4 + IPv6, extension headers walked, fragments dropped).
3. `UdpForwarder` / `TcpForwarder` classify each new flow using `DomainCache` (populated by intercepted DNS A/AAAA responses and passive TLS SNI), then ask `RoutingEngine` for a decision.
4. `NetworkManager` (via `NetworkBinder`) provides a socket, calls `VpnService.protect()` **before** `Network.bindSocket()`, so every outbound connection is explicitly bound to the chosen Wi-Fi or cellular `Network` and cannot loop back into the TUN or bypass the VPN.
5. Return packets are synthesized with correct IPv4/IPv6 + UDP/TCP checksums (`PacketBuilder`) and written back to the TUN.

## Technology / Compatibility
- Kotlin, Jetpack Compose + Material 3, Room, DataStore, Coroutines/Flow, AndroidX Navigation.
- `minSdk = 26` (Android 8.0), `targetSdk = 36`; verified builds with AGP 9.5.3 built-in Kotlin + KSP (`android.disallowKotlinSourceSets=false` required for KSP compatibility).
- Foreground service type `specialUse` with `FOREGROUND_SERVICE_SPECIAL_USE` on Android 14+, `POST_NOTIFICATIONS` on Android 13+.
- No NDK/JNI or third-party native forwarding binary in this release.

## Library / Engine Evaluation
Evaluated before implementing the forwarding layer:

| Option | License | Android | TCP/UDP | Per-connection network | DNS visibility | Decision |
|---|---|---|---|---|---|---|
| `hev-socks5-tunnel` / `tun2socks` (native) | MIT/BSD/GPL variants depending on project | Requires NDK + bundled binaries | Yes (mature) | Needs custom SOCKS target routing per flow; not out-of-the-box | via local DNS/DNS leak config | Not selected: build/supply-chain complexity and lack of direct `android.net.Network` binding |
| `badvpn` / `zdtun` (native) | GPL/Apache depending on component | NDK required | Yes | Needs custom platform integration | partial | Not selected: integration cost and license obligations |
| App-level HTTP/SOCKS proxy | AndroidX | Yes | Limited | Yes | No system-wide capture | Rejected: not a system-wide router |
| **Embedded Kotlin userspace forwarder** (selected) | App code (no third-party native libs) | Pure JVM on Android | Yes | Direct `VpnService.protect` + `Network.bindSocket` per flow | In-stream DNS + SNI parsing | **Selected** |

### Why an embedded forwarder instead of a full TCP/IP stack?
We implement only the subset needed for transparent forwarding: TCP handshake/state emulation bridging each TUN flow to a real outbound `SocketChannel`, UDP NAT sessions over `DatagramSocket`, DNS parsing, TLS ClientHello SNI parsing, and IPv4/IPv6 packet synthesis. We do **not** implement a general-purpose host stack (no listening sockets, no IP fragmentation reassembly, no TCP congestion control/reordering). This keeps per-connection Android `Network` selection explicit and the code auditable. The `NetworkBinder` interface isolates socket creation so a vetted native engine could replace the forwarders without changing routing, rules, DNS, or UI layers.

## Modules
- `core/network/NetworkManager.kt` — discovers Wi-Fi/cellular `Network`s, calls `requestNetwork()` for cellular without ever calling `bindProcessToNetwork()`, exposes `StateFlow<NetworkSnapshot>`, provides protected + network-bound sockets.
- `core/vpn/DualRouteVpnService.kt` — TUN lifecycle, foreground notification, packet loop, `protect()`, fail-closed shutdown.
- `core/vpn/DualRouteRuntime.kt` — process-wide shared runtime state (rules/settings flows, tracker, cache).
- `core/forwarding/` — `PacketParser`, `PacketBuilder`, `IpFormat`, `ConnectionTracker`, `TcpForwarder`, `UdpForwarder`.
- `core/dns/` — `DnsParser` (A/AAAA/CNAME, name compression), `DomainCache` (TTL, multiple IPs per domain, SNI/DNS sources).
- `core/sni/SniParser.kt` — passive TLS ClientHello SNI metadata parser; no decryption.
- `core/routing/RoutingEngine.kt` — rule precedence, fallback policies, strict unknown mode.
- `data/db/` — Room `RoutingRuleEntity`, `RoutingRuleDao`, `RoutingDatabase`, type converters.
- `data/repo/` — `RuleRepository` (validation, duplicate prevention), `SettingsRepository` (DataStore).
- `data/model/` — shared domain models.
- `ui/` — Compose Material 3 screens: Dashboard, Rules, Add/Edit Rule, Live Connections, Settings.

## Routing Decision Model
- Decision point: **per connection/flow** (TCP SYN / first UDP packet). Existing TCP flows keep their network for their entire lifetime.
- Domain signals (in order): DNS query name → DNS answer cache (TTL, includes CNAME mapping) → TLS SNI → unknown.
- Rule precedence: `EXACT` > `WILDCARD` (subdomains of rule domain) > `DOMAIN_AND_SUBDOMAINS` (parent domain and its subdomains) > default.
- Unknown destination: configured default network, marked `UNKNOWN`; strict mode blocks.
- Fallback policies when selected network is unavailable: `FALLBACK_TO_DEFAULT`, `BLOCK_CONNECTION`, `RETRY_UNTIL_AVAILABLE` (bounded 5s wait for preferred network, then block).

## Security & Privacy
- No HTTPS decryption, no root CA, no credential/body capture, no external telemetry.
- Rules and flow metadata are local-only; connection logging can be disabled/cleared; query parameters/paths are never logged or available.
- All outbound sockets are protected (`VpnService.protect`) to prevent loops; own app excluded from TUN.
- Packet lengths/headers validated; malformed packets and fragments dropped.
- IPv6 route is always advertised on the TUN so IPv6 cannot silently bypass the VPN; when IPv6 forwarding is toggled off, IPv6 packets are dropped (fail-closed).

## Known Limitations (see README for details)
- Embedded TCP forwarder is a conservative userspace bridge, not a full RFC TCP stack: IP fragmentation/reassembly, TCP retransmission/reordering, window scaling, and PMTU discovery are not fully implemented. Congested/lossy links or unusual TCP options may cause stalls; a vetted native stack is recommended for carrier-grade reliability.
- HTTPS URL paths are impossible to see without TLS MITM (intentionally not implemented).
- DoH/DoT/ECH/IP-literal traffic may hide domain names; default/strict policy applies.
- SNI observed after a TCP connection is already established is recorded for future flows, not used to reroute the live connection.
- ICMP is not forwarded (dropped inside TUN; never leaks).
- OEM/device-dependent simultaneous Wi-Fi + cellular support; dual-SIM carried via `Network` objects without special SIM-slot selection.
- Private DNS / captive portals may behave unexpectedly.
