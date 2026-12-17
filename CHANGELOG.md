# Changelog

> **History note:** This workspace snapshot does not contain a `.git` repository history. Versions prior to **1.36** below are reconstructed from source file headers, comments, and `KNOWN_GOOD.md` and are marked *(uncertain version mapping)* where exact version boundaries cannot be verified. Going forward, every release updates `CHANGELOG.md` and `README.md`.

---

## [1.37] — Current Build (`versionCode = 38`)

### Fixed (Task 1 — YouTube Search / Partial Internet Failures Over VPN)
- **Root cause identified:**
  1. `establishTunInterface` called `.setUnderlyingNetworks(null)` without `.setMetered(false)`, causing Android's `ConnectivityManager`/NetworkMonitor to fail or delay validation and inherit cellular meteredness/Data Saver policies when device Wi-Fi was off.
  2. When DHCP returned a single private router DNS IP (e.g., `192.168.1.1`), `addedDnsCount` was non-zero so `1.1.1.1`/`8.8.8.8` were skipped — exposing requests to consumer router DNS resolvers that drop or mangle `HTTPS` (Type 65) records, large replies, or Private DNS DoT (`TCP/853`).
  3. Outbound IPv6 packets arriving on the TUN interface were silently dropped instead of failing fast, forcing Cronet/YouTube Happy Eyeballs sockets to stall waiting on IPv6 connect/QUIC timeouts.
- **Fixes applied (`Mt7601uVpnService.kt`, `Mt7601uVpnPackets.kt`):**
  - Configured VPN builder with `.setUnderlyingNetworks(emptyArray())` and `.setMetered(false)` (Android Q+ / API 29+).
  - Prioritized public DNS servers (public DHCP DNS → `1.1.1.1` & `8.8.8.8` → private RFC1918 router DNS fallback) and added critical priority protection for Private DNS DoT (`TCP/853`) and DNS (`53`).
  - Synthesizes **RFC 4443 ICMPv6 Destination Unreachable (`Type 1, Code 1`)** with valid RFC 8200 pseudo-header checksums back into the TUN for non-multicast/non-`::` IPv6 traffic so dual-stack stacks fall back to IPv4 immediately.

### Performance (Task 2 — A-MPDU / Block Ack, USB Aggregation & Queue Drop Reduction)
- **A-MPDU / Block Ack support (`Mt7601uSessionFrames.kt`, `Mt7601uSessionEngine.kt`, `Mt7601uVpnPackets.kt`, `Mt7601uWpa2CompleteFrames.kt`):**
  - Advertises A-MPDU capability in HT Capabilities IE (Tag 45) when `ampduAggregationEnabled` is active.
  - Configures `MT_MAX_LEN_CFG = 0x000A3FFF` (64 KB A-MPDU limit, restored on disconnect).
  - Supports STA-initiated `ADDBA Request` (TID 0, buffer window 16), responder handling for incoming AP `ADDBA Request` (updates `MT_WCID_1_ADDR_DW1` `BIT(16 + tid)` + replies `ADDBA Response`), `ADDBA Response` negotiation, and `DELBA` teardown.
  - Emits 26-byte 802.11 QoS Data MPDUs (`FC = 0x4188`/`0x0188`, TID 0) with TXWI `MT_TXWI_FLAGS_AMPDU` + MPDU density and `BA_WINDOW` during active Block Ack sessions.
  - Added user toggle `A-MPDU / Block Ack` (`SpeedDebugSettings.ampduAggregationEnabled`, default `true`) in both **Diagnostics** and **Speed Debug Settings**.
- **USB Aggregation & Buffer Decoupling (`Mt7601uPassiveScanner.kt`, `Mt7601uSessionEngine.kt`, `Mt7601uVpnService.kt`):**
  - Gated `MT_USB_DMA_CFG_RX_BULK_AGG_EN` dynamically via `buildUsbDmaConfigValue(inMaxPacket, rxAggregationEnabled)`.
  - Added brief coalescing (`350 µs` park when another bulk OUT URB is already in flight and queue temporarily empties) to raise frames-per-URB without stalling idle interactive traffic.
  - Increased RX async parse pool & queue capacity (`16 → 48`), decoupled RX→TUN delivery via a dedicated 384-slot `rxToTunQueue` + `mt7601u-tun-writer` thread, and tuned TX queue (`192` slots) with bounded `NORMAL`-traffic backpressure (`750 µs × 2` at ≥ 75% fill) to cut `RX queue` and `TX queueFull` drops without bufferbloat.

### Added (Task 3 & 4 — Connection Failure Telemetry & Documentation)
- Privacy-preserving `ConnectionFailureTracker` (hashed 64-bit flow keys only; zero IPs/domains stored or logged) tracking `DNS fail`, `TCP reset/timeout`, and `IPv6 rejected`, displayed in **Diagnostics** UI and exported via the **Copy** report button.
- Added full GitHub documentation: `README.md`, `CHANGELOG.md`, and `docs/DEVELOPMENT.md`.

---

## [1.36] *(Observed Baseline in Workspace Prior to v1.37)*

- Added USB transfer health monitor tracking per-second bulk IN/OUT failure rates, short/timeout reads, bulk max-packet count mode, and automatic `"possible USB cable/power issue"` diagnosis when hardware/cable errors spike.
- Audited and hardened the critical TX slack reservation (`32` slots) so `txAckOrDnsDrops` stays protected across all enqueue paths.
- Switched RX IPv4/TCP/UDP checksum handling from trusting `MT_RXINFO` / `MT_FCE` hardware flags (which produce false positives on MT7601U) to software IPv4 + L4 pseudo-header verification (`checkIpv4AndL4Checksum`) with redacted `[HW_FALSE_POS]` / `[SW_CORRUPT]` sample capture in Diagnostics.
- Enabled 4-stream parallel 25 MB HTTPS speed testing and RX drop category breakdown (`broadcast/other`, `IPv6`, `decrypt`, `queue`).

---

## Pre-1.36 Milestones *(Uncertain Version Mapping — `.git` History Unavailable)*

- **TX EP Split & Parallel USB URBs:** Separated TX bulk OUT into AC_VO (`EP 0x05`) for ACK/DNS/ARP/EAPOL and AC_BE (`EP 0x08`) for bulk data with multi-URB inflight pipelining, cutting bulk OUT turnaround latency.
- **Open Wi-Fi One-Tap Connect & Channels 1–13 Scan:** Added password-free Open AP connection path (bypassing WPA2 handshake directly to DHCP) and expanded active/passive scan coverage across channels 1–13.
- **MTU / MSS Clamping & Fragmentation:** Added `1420 B` TUN MTU, `1380 B` bidirectional TCP MSS clamping, and IPv4 fragmentation/reassembly support.
- **Background Foreground Service:** Added `Mt7601uSessionService` (`connectedDevice`, `START_STICKY`, `PARTIAL_WAKE_LOCK`, `WifiLock`, encrypted sticky restore via `PassphraseKeystore`, notification rate/Stop controls, battery & MIUI/Xiaomi shortcuts).
- **802.11n HT Rates (MCS 0–7):** Added Tag 45 HT Capabilities IE in association requests, HT mixed-mode TXWI rate encoding (`MCS7 → MCS5 → MCS3 → OFDM`), TX status diagnostics (`Tag45Sent`, `rate_ctl`), and per-link `HtOfdmRateController`.
- **Diagnostics Overhaul:** Separated USB idle wait vs. data processing time, refined bottleneck and bufferbloat heuristics, added per-app monitor & blocklist (`Apps` tab).
- **Steps 1–17 Foundation:** Complete rootless MT7601U bring-up pipeline (`148F:2878 → 148F:7601`), frozen Step 3 firmware uploader (`FirmwareLoaderKnownGood.kt` avoiding `vendor_reset` `0x8000` hang), runtime `mt7601u.bin` download/picker (`Mt7601uFirmwareManager.kt`), hardware AES-CCMP (`WIV=0`/`WIV=1`), DHCP, and `Mt7601uVpnService`.
