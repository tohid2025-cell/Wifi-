# USB Switcher (Wifi-2.0)

**Version:** 1.37 (`versionCode 38`)  
**Platform:** Android 7.0+ (`minSdk 24`, `targetSdk 36`) — No root required

**USB Switcher** drives a MediaTek **MT7601U** USB Wi-Fi dongle directly from an unrooted Android device using Android's `UsbManager` host APIs, connects to Open or WPA2-PSK Wi-Fi networks in userspace, and routes phone internet traffic through an Android `VpnService` TUN interface.

---

## Supported Hardware

- **MediaTek MT7601U** USB 2.0 802.11b/g/n (2.4 GHz, 20 MHz, 1T1R up to 72.2 Mbps HT MCS7):
  - Wi-Fi mode VID/PID: `148F:7601`
  - Zero-CD / mass-storage boot mode VID/PID: `148F:2878` (automatically mode-switched via SCSI BOT `vendor=0x148F` / `0x04` command to `148F:7601`)
- Reference dongle chip catalog & USB ID database lookups included for identification on the **Dongle Info** tab (`DongleChipCatalog.kt`, `UsbIdsLookupRepository.kt`).
- Requires Android USB Host (OTG) support and a reliable OTG adapter/cable with stable 5V USB power.

---

## Key Features

- **Rootless 17-Step Hardware Bring-Up:**
  - SCSI Zero-CD mode switch (`148F:2878` → `148F:7601`), USB endpoint discovery, firmware upload (`mt7601u.bin`), eFuse EEPROM read, MCU in-band command engine, MAC/WCID/BBP/RF initialization, VCO/TXDCOC/LOFT/TXIQ/RXIQ/DPD/TSSI/RXDC calibration, Passive & Active Channel 1–13 scan, Open & WPA2-PSK 4-Way Handshake + hardware AES-CCMP encryption, DHCPv4 lease + ARP + ICMP, and continuous session engine.
- **One-Tap Quick Connect & Saved Passwords:**
  - Supports **WPA2-PSK** (passphrase encrypted at rest in Android `KeyStore` via `PassphraseKeystore.kt`) and password-free **Open Wi-Fi** networks.
- **802.11n HT + A-MPDU / Block Ack (20 MHz):**
  - Advertises 20 MHz HT Capabilities (Tag 45, MCS 0–7) during association with hardware rate fallback (`MCS7 → MCS5 → MCS3 → OFDM`).
  - Supports bidirectional 802.11n **A-MPDU / Block Ack** (`ADDBA Req`/`Resp`, `DELBA`, `MT_MAX_LEN_CFG`, QoS Data TID 0) plus coalesced USB TX bulk URBs and USB RX bulk aggregation (`MT_USB_DMA_CFG`), with a runtime **A-MPDU / Block Ack** toggle in Diagnostics & Debug Settings.
- **Userspace `VpnService` Internet Bridge (`Mt7601uVpnService`):**
  - Routes device IPv4 traffic (`0.0.0.0/0` minus local LAN bypass), performs TCP MSS clamping (`1380 B`), IPv4 fragmentation when needed, NATless L3->802.11 bridging, ARP resolution cache, DHCP renewal & Group-key rekey handling, and **RFC 4443 ICMPv6 fail-fast** so dual-stack apps fall back immediately to IPv4 instead of stalling.
  - Configured as an **unmetered** VPN with explicit public DNS prioritization so Android validates the network cleanly.
- **Background Persistence (`Mt7601uSessionService`):**
  - Runs as an Android `connectedDevice` foreground service (`START_STICKY`) with persistent notification (connected SSID, live TX/RX throughput, Stop action), `PARTIAL_WAKE_LOCK`, `WifiLock`, battery optimization prompt, and MIUI/Xiaomi Autostart/Battery shortcut.
- **Per-App Monitor & Firewall (`Apps` tab):**
  - Live per-UID traffic accounting and per-app blocking rules (`AppTrafficMonitor.kt`, `BlockedAppsStore.kt`).
- **Diagnostics & Built-In Speed Test (`DiagnosticsEngine`):**
  - Latency pings (`Router`, `1.1.1.1`, `8.8.8.8`), DNS resolver check, 4-stream HTTPS speed test (`25 MB` download + upload), active link status (HT/OFDM, `ADDBA`/BA window, USB cable/power failure detector, RX/TX queue & drop breakdowns), per-connection failure counters (`DNS fail`, `TCP reset/timeout`, `IPv6 rejected`), and a one-tap **Copy** report button.

---

## Architecture

```
Android Apps (IPv4 / IPv6 packets)
        │
        ▼
┌────────────────────────────────────────────────────────┐
│ Android VpnService TUN (MTU 1420, Unmetered)           │
│ • IPv6 ──► ICMPv6 Type 1 Code 1 fail-fast back to TUN  │
│ • IPv4 ──► MSS clamp (1380), priority classify, NAT-L2 │
│ • RX→TUN decoupled queue (384 slots, writer thread)    │
└───────▲────────────────────────────────────┬───────────┘
        │ Rx IPv4 (hw CCMP decrypt + SW L3/L4 checksum) │ Tx PrioritizedQueue (192)
        │                                    ▼
┌───────┴────────────────────────────────────────────────┐
│ Mt7601uSessionEngine + Mt7601uSessionService (FG Svc)  │
│ • QoS / 802.11 MPDU framing, A-MPDU ADDBA / Block Ack  │
│ • WPA2 HW CCMP (WCID 1 PTK, WCID 126 GTK, WIV=0/1)     │
│ • Rate controller (HT MCS7..3 ⇄ OFDM 54..6), Keepalive │
│ • DHCP renewal, Group M1/M2 rekey, ARP responder       │
└───────▲────────────────────────────────────┬───────────┘
        │ Parallel Bulk IN URBs (EP 0x84)    │ Coalesced Bulk OUT URBs:
        │ MT_USB_DMA_CFG RX agg + parseQueue │ • EP 0x05 VO (ACK/DNS/ARP)
        │                                    │ • EP 0x08 BE (Bulk data)
        ▼                                    ▼
┌────────────────────────────────────────────────────────┐
│ Android UsbDeviceConnection ⇄ MediaTek MT7601U         │
│ (EP0 Ctrl: MCU cmds/regs, EP 0x84/0x85 IN, 0x04..0x09) │
└────────────────────────────────────────────────────────┘
```

---

## Repository File Map

```
Wifi-2.0/
├── KNOWN_GOOD.md                         # Frozen firmware uploader baseline & vendor_reset root cause
├── README.md                             # This file
├── CHANGELOG.md                          # Version history
├── docs/
│   └── DEVELOPMENT.md                    # Bring-up Steps 1–17 log, hardware quirks, working settings
├── reference/
│   └── linux-mt7601u/                    # Upstream Linux mt7601u driver reference sources/headers
├── gradle/libs.versions.toml             # Gradle version catalog
└── app/
    ├── build.gradle.kts                  # App build config (versionCode 38, versionName "1.37")
    └── src/
        ├── main/java/com/example/
        │   ├── MainActivity.kt           # Single-activity entry + Compose UI host
        │   ├── ui/                       # Jetpack Compose Material 3 screens & Step 1–17 cards
        │   │   ├── UsbSwitcherScreen.kt  # Main tabs: Quick Connect / Steps / Apps / Info
        │   │   ├── Mt7601uQuickConnectCard.kt # One-tap connect UI (Open & WPA2)
        │   │   ├── Mt7601u*Card.kt       # Step-by-step developer diagnostic cards (Steps 1–17)
        │   │   ├── Mt7601uAppsTab.kt     # Per-app traffic stats & VPN blocklist
        │   │   ├── DiagnosticsScreen.kt  # Speed test, latency, drops, A-MPDU & failure counters
        │   │   ├── DebugSpeedScreen.kt   # Runtime tuning toggles (HT, A-MPDU, agg, USB)
        │   │   ├── DongleInfoScreen.kt   # USB descriptor & chip catalog inspector
        │   │   └── SettingsScreen.kt     # Background persistence, battery & MIUI shortcuts
        │   ├── update/                   # App update helpers
        │   └── usb/                      # MT7601U USB host, Wi-Fi MAC, crypto & VPN stack
        │       ├── FirmwareLoaderKnownGood.kt  # Frozen Step 3 loader (DO NOT MODIFY)
        │       ├── Mt7601uFirmwareManager.kt   # Runtime firmware download/picker & cache
        │       ├── ScsiBotProtocol.kt          # Step 1 Zero-CD SCSI mode switcher
        │       ├── Mt7601uProtocol.kt          # Core constants, EP0 helpers, firmware parser
        │       ├── Mt7601uEepromReader.kt      # Step 4 eFuse EEPROM & MAC reader
        │       ├── Mt7601uMcuTester.kt         # Step 5 MCU in-band command helpers
        │       ├── Mt7601uMacInitializer.kt    # Step 6 MAC register table & DMA setup
        │       ├── Mt7601uBbpWcidInitializer.kt# Step 7 BBP ready + WCID/key clear
        │       ├── Mt7601uBbpInitializer.kt    # Step 8 BBP init table
        │       ├── Mt7601uRfInitializer.kt     # Step 9 RF bank register init
        │       ├── Mt7601uCalibrator.kt        # Step 10 RF/BBP calibration suite
        │       ├── Mt7601uRxdcCalibrator.kt    # Step 11 RXDC calibration (with rx_enable)
        │       ├── Mt7601uRadioBootstrap.kt    # Orchestrates Steps 3–11 radio bring-up
        │       ├── Mt7601uPassiveScanner.kt    # Step 12 passive beacon RX + RX DMA config
        │       ├── Mt7601uActiveScanner.kt     # Step 13 active ch 1–13 probe scan + HT summary
        │       ├── Mt7601uMgmtFrames.kt        # 802.11 auth/assoc/probe/TXWI builders
        │       ├── Mt7601uOpenAuthenticator.kt # Step 14 Open auth + assoc verification
        │       ├── Mt7601uWpa2Crypto.kt        # Step 15a PBKDF2, PRF, HMAC-SHA1, AES-KW, CCMP
        │       ├── Mt7601uWpa2Frames.kt        # EAPOL M1..M4 & RSN IE builders/parsers
        │       ├── Mt7601uWpa2Authenticator.kt # Step 15b WPA2 handshake verification
        │       ├── Mt7601uWpa2CompleteFrames.kt# Protected/open data MPDU & TXWI frame builders
        │       ├── Mt7601uWpa2Connector.kt     # Step 15c full WPA2 + PTK/GTK WCID install
        │       ├── Mt7601uDhcpFrames.kt        # DHCP DISCOVER/REQUEST/OFFER/ACK codecs
        │       ├── Mt7601uDhcpClient.kt        # Step 16a DHCP offer test
        │       ├── Mt7601uDhcpPingFrames.kt    # ARP & ICMPv4 builders/parsers
        │       ├── Mt7601uDhcpPingClient.kt    # Step 16b+16c lease + ARP + ping check
        │       ├── Mt7601uSessionFrames.kt     # Session RX parser, A-MPDU ADDBA/DELBA, rate ctrl
        │       ├── Mt7601uSessionEngine.kt     # Step 17a continuous TX/RX USB URB engine
        │       ├── Mt7601uSessionService.kt    # Foreground connectedDevice sticky service
        │       ├── Mt7601uVpnPackets.kt        # TUN IPv4/IPv6 inspection, MSS, frag, fail tracker
        │       ├── Mt7601uVpnService.kt        # Step 17b Android VpnService + TUN writer thread
        │       ├── SpeedDebugConfig.kt         # Runtime debug toggles & atomic telemetry
        │       ├── DiagnosticsEngine.kt        # Ping/DNS/HTTPS speed test & Copy report builder
        │       ├── SpeedTestRunner.kt          # 4-stream parallel HTTPS benchmark runner
        │       ├── PassphraseKeystore.kt       # AndroidKeyStore AES-GCM passphrase storage
        │       └── UsbSwitcherViewModel.kt     # Main ViewModel & Quick Connect orchestrator
        └── test/java/com/example/              # JUnit + Robolectric unit tests (33 test files)
```

---

## Build & Install

### Prerequisites
- JDK 11+ (project compiles with Java 11 source/target compatibility)
- Android SDK (`compileSdk 36`, `minSdk 24`, `targetSdk 36`)

### Build APK
```bash
./gradlew :app:assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`

### Install on Device
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Run Unit Tests
```bash
./gradlew :app:testDebugUnitTest
```
*(In offline build environments with pre-cached Robolectric jars, pass `-Drobolectric.offline=true -Drobolectric.dependency.dir=<path-to-instrumented-jars>` via `JAVA_TOOL_OPTIONS`.)*

---

## Firmware Handling (`mt7601u.bin`)

- The MediaTek MT7601U firmware binary (`mt7601u.bin`, `45,412` bytes: `32 B` header + `45,380 B` ILM) is **not bundled or committed** in the repository.
- `Mt7601uFirmwareStorage` (`Mt7601uFirmwareManager.kt`) obtains `mt7601u.bin` at runtime on the device via:
  1. Direct HTTPS download (default: official Linux `linux-firmware.git` `mediatek/mt7601u.bin` URL, configurable in UI), or
  2. Android file picker (`OpenDocument`) to import a user-supplied `mt7601u.bin`.
- Downloaded/imported firmware is validated via `Mt7601uProtocol.parseFirmwareImage()` and cached in app-private storage (`filesDir/firmware/mt7601u.bin`).

---

## How to Use

1. Launch **USB Switcher** and ensure `mt7601u.bin` is downloaded or imported on first setup.
2. Plug in the MT7601U USB Wi-Fi dongle (`148F:2878` or `148F:7601`) over USB OTG and grant the Android USB permission prompt.
3. On the **Quick Connect** card, tap **Scan** to discover 2.4 GHz networks on channels 1–13.
4. Select an **Open** or **WPA2-PSK** network (enter the passphrase once if WPA2; optionally keep **Save password** enabled) and tap **Connect**.
5. Approve the Android **VPN connection** dialog on first launch and grant notification permission (Android 13+) for the persistent background status bar notification.
6. Leave **Keep running in background** enabled and optionally disable battery optimization under **Settings** so the VPN stays active when the app is swiped away.

---

## Diagnostics Guide

Open **Diagnostics** and tap **Run Check** to test live link quality and inspect telemetry:

- **Latency & DNS:** Router ping, `1.1.1.1`, `8.8.8.8`, and DNS lookup status.
- **Throughput:** 4-stream parallel HTTPS download (`25 MB`) and upload test.
- **Link Info:** Current TX rate (`HT MCS0..7` or `OFDM`), `Tag 45` assoc status, AP HT summary, `A-MPDU / Block Ack` negotiation state (`TX: active/off | RX: active/off`), and `USB Transfer Health` (flags potential OTG cable/power faults if bulk error bursts or unexpected device resets occur).
- **Queue & Drop Counters:**
  - `Packets/xfer`: Average frames packed per USB bulk OUT URB (`> 1.0` confirms multi-frame TX USB aggregation).
  - `TX queue avg/max` & `queueFull`: Queue occupancy and drops; `txAckOrDnsDrops` should stay near `0` thanks to priority protection + EP `0x05` VO routing.
  - `RX breakdown`: Categorizes filtered frames (`broadcast/other`, `IPv6`, `decrypt`, `queue`, `malformed`) and hardware vs. software L3/L4 checksum checks (`rxHwCsumFlagged` vs. verified `rxCsumErrors`).
- **Connection Failure Counters:** Live privacy-safe tallies (`DNS fail`, `TCP reset/timeout`, `IPv6 rejected`) with zero IP or domain logging.
- **Toggles & Copy Report:** Toggle `A-MPDU / Block Ack`, `HT Rates`, or `USB TX/RX Aggregation` directly in Diagnostics or Debug Speed settings, and use **Copy** to export the sanitized diagnostic text report.

---

## Known Issues & Limitations

- **2.4 GHz 20 MHz only:** MT7601U is single-stream 802.11b/g/n on channels 1–13; 5 GHz / Wi-Fi 5+ is unsupported by the hardware.
- **Channel change:** If the router switches Wi-Fi channel while disconnected, trigger a fresh scan before reconnecting.
- **Cable / OTG power sensitivity:** Cheap or loose USB OTG adapters can cause bulk IN/OUT `-1` / timeout spikes; the Diagnostics health indicator highlights hardware/cable disconnects separately from software queue drops.
- **Hardware testing pending for v1.37:** A-MPDU Block Ack negotiation + 26-byte QoS TX framing (`useAmpduQos`), unmetered VPN validation, and Chromium/YouTube search behavior over `v1.37` should be verified on physical MT7601U hardware (a fallback toggle is provided in Diagnostics & Speed Debug settings).

---

## Roadmap

- Automatic background reconnect improvements with AP channel-move recovery
- Further TX/RX throughput tuning under sustained mixed-traffic loads
- Broader compatibility testing across additional routers with `A-MPDU` & `802.11n` protection modes
- Extended multi-chipset exploration via the Dongle Chip Catalog
