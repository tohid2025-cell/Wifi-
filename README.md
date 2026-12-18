# USB Switcher

**Version:** 1.43 (`versionCode 44`)  
**Platform:** Android 7.0+ (`minSdk 24`, `targetSdk 36`) — No root required

**USB Switcher** drives a MediaTek **MT7601U** USB Wi-Fi dongle directly from an unrooted Android device using Android's `UsbManager` host APIs, connects to Open or WPA2-PSK Wi-Fi networks in userspace, and routes phone internet traffic through an Android `VpnService` TUN interface.

---

## Supported Hardware

- **MediaTek MT7601U** USB 2.0 802.11b/g/n (2.4 GHz, 20 MHz, 1T1R up to 72.2 Mbps HT MCS7) — **Full Driver (`Mt7601uChipDriver`)**:
  - Wi-Fi mode VID/PID: `148F:7601`
  - Zero-CD / mass-storage boot mode VID/PID: `148F:2878` (automatically mode-switched via SCSI BOT `vendor=0x148F` / `0x04` command to `148F:7601`)
- **Realtek RTL8188FTV / RTL8188FU** (`0BDA:F179`) — **Stage-1 Identification Stub (`Rtl8188ftvStubDriver`)**:
  - Reads USB descriptors, verifies expected bulk endpoints (`IN` + `2x OUT`), and performs read-only EP0 register inspection (`REG_SYS_CFG`, `REG_CR`, `REG_EFUSE_CTRL`, `REG_MACID`). Scan, connect, firmware upload, and TX/RX remain disabled until Stage-2/3 support is added.
- Built-in chip lookup table, `WifiChipDriver` registry, remote manifest hook architecture (disabled by default), & USB ID lookup cache in **Advanced → Dongle Info**.
- Requires Android USB Host (OTG) support and a reliable OTG cable with stable 5V USB power.

---

## App Signing & In-App Updates (Important)

- **First-time install note:** Installing **v1.42+** requires **uninstalling the old app once** because previous builds used different keys. After installing this release once, every future release signed by the permanent release key updates smoothly **in-app**.
- **Update repository:** Checks **only** `tohid2025-cell/Wifi-` GitHub Releases.
- **Signing Certificate SHA-256 Fingerprint (`app/release.keystore`, alias `usbswitcher`):**
  `FA:3E:80:DF:63:92:93:15:CF:44:82:D1:41:7E:5B:04:88:0E:66:31:19:1C:30:DB:DD:A3:C9:11:9B:15:55:34`

---

## Key Features (v1.43)

- **Layered iOS-Style Glass UI & Clean Tile Home Layout (`GlassTheme.kt`, `HomeAndStartupUi.kt`, `UsbSwitcherScreen.kt`, `Mt7601uQuickConnectCard.kt`):**
  - Two-layer glassmorphism (`GlassCard` base + `GlassTopCard` elevated + `GlassDialog` frosted modals) with `RenderEffect` blur on Android 12+ and rich translucent fallback on Android 7–11.
  - Streamlined **Home** layout: Top Dongle/Wi-Fi Status Hero card → compact live **"Dongle speed"** meter → grid of 8 app-style tiles (**Speed**, **Apps**, **Diagnostics**, **Update**, **Dongle Info**, **Settings**, **Driver Lab**, **Speed Debug**) that open dedicated full in-app pages with back navigation → Wi-Fi Quick Connect list.
- **Dedicated Dongle Speed Page & History (`SpeedPage.kt`, `SpeedDebugConfig.kt`, `SpeedTestRunner.kt`):**
  - Speed tests bind directly to `Mt7601uVpnController.currentVpnNetwork()` so measurements reflect only **Dongle speed** (never bypassing over phone Wi-Fi or mobile data), with real-time RX/TX readouts, Start/Stop controls, and persistent test **History** with Clear.
- **Per-App VPN Split-Tunnel Control (`VpnAppRoutingStore.kt`, `Mt7601uVpnService.kt`, `Mt7601uAppsTab.kt`):**
  - Toggle between **All apps** and **Selected apps only**, filter installed apps with real icons and search, and choose per app whether traffic routes through the dongle VPN or uses the phone's normal network (`addAllowedApplication` / `addDisallowedApplication`), with one-tap reconnect when VPN is active.
- **Signal-Only Notification & Floating Signal Bubble (`BackgroundPersistencePrefs.kt`, `Mt7601uSessionService.kt`, `FloatingSignalBubbleManager.kt`):**
  - Persistent foreground notification displays signal tier (`Very close`, `Good`, `Medium`, `Weak`) and bars alongside live RX/TX Mbps—never showing the Wi-Fi SSID.
  - Optional draggable circular **Floating Signal Bubble** (green/yellow/red signal ring + dBm) with edge-snapping and guided overlay + MIUI/HyperOS pop-up permission controls in **Settings**.
- **Detach Ranking, Auto-Scrolling Step Lists & APK Cache Cleanup:**
  - `FailureDiagnosticsEngine` ranks `"Insufficient USB OTG power, loose connector, or faulty OTG cable"` (`usb_otg_power_cable`) `#1` when `"USB DETACHED"` or detach-linked `controlTransfer ret=-1` is seen; passive/active scan `MAC_SYS_CTRL` verify failures caused by USB detach become non-fatal warnings (`detachWarning`).
  - Startup and scan/connect Matrix step lists auto-scroll to keep the active bottom step card unclipped; `ApkUpdateInstaller` cleans `cacheDir/apk_updates` on startup and after install/failure and shows cache size + **Clear** in **Settings**.

### Preserved from v1.42 & Earlier

- **Permanent Release Signing, Single-Repo Updater & PackageInstaller Session Flow:**
  - Configured permanent `app/release.keystore` + `keystore.properties` for release builds (`tohid2025-cell/Wifi-`) with a CI guardrail verifying the expected SHA-256 certificate fingerprint on every workflow run.
  - Restricted auto-update queries strictly to `tohid2025-cell/Wifi-`.
  - Upgraded APK installation to Android's **`PackageInstaller` Session API** with status broadcast handling (`STATUS_PENDING_USER_ACTION`, `STATUS_SUCCESS`, `STATUS_FAILURE_CONFLICT`, `INCOMPATIBLE`, `INVALID`, `STORAGE`, `BLOCKED`, `ABORTED`).
  - Added pre-install checks (`canRequestPackageInstalls()`, exact asset size, published SHA-256 digest when present, signing certificate SHA-256 comparison against the installed app, `versionCode` > installed, and free internal storage) with evidence-ranked causes and actionable fixes (only citing unknown-sources permission when `canRequestPackageInstalls()` is `false`).
  - Replaced separate top/Advanced banners with **one small update card** directly under the dongle status hero card, showing `"Updated to vX"` after an upgrade and clearing old failure panels immediately upon success.
- **v1.41 Core Preserved:**
  - Startup GitHub Releases check runs silently in the background: background failures show zero cards on **Home**, displaying only a compact dismissible line inside **Advanced → Settings** while reserving full `"Possible Causes"` panels for manual update checks or APK install failures.
  - `FailureDiagnosticsEngine` strictly separates `UPDATE_CHECK`, `APK_INSTALL`, `USB_STAGE1`, and `WIFI_STEP_OR_LINK` domains so offline update checks never emit `"Install unknown apps"` or MT7601U hardware registers (`rate_ctl=0x4007`).
- **Home Layout Polish, Sanitized USB Descriptors & Matrix Bring-Up Overlay:**
  - Sanitized USB descriptor parsing strips corrupted control/non-ASCII glyphs (e.g. `"Љ"` on `148F:2878` storage-mode cards and saved dongle history), fixes `"Wi-Fi Networks (N)"` header wrapping, and removes the duplicate green Connected banner below the hero card.
  - Tapping **Scan** or **Connect** launches a translucent **Matrix Bring-Up Overlay (`BringupMatrixOverlay`)** rendering real hardware initialization steps sliding up from the bottom (`ACCESS GRANTED` / `ACCESS DENIED`), with **Retry**/**Close** on error.
- **Web Loading, DNS `AAAA` Suppression, Optional QUIC Fallback & Web Health:**
  - Bidirectional TCP MSS clamping via `effectiveTcpMssForMtu(mtu)` (`1320` at MTU `1400`, `1420` at MTU `1500`) alongside RFC 1191/4443 IPv4 DF & IPv6 fail-fast handling.
  - DNS `AAAA` (`QTYPE=28`) suppression (`blockDnsAaaaEnabled = true` by default): immediately returns an empty `NOERROR` reply to the TUN on TX `AAAA` queries and strips stray `AAAA` answers from RX DNS responses cleanly with recomputed IPv4/UDP checksums.
  - Optional QUIC (`UDP 443`) fallback toggle (`dropQuicUdp443`, default `false`) injecting ICMP Type 3 Code 3 Port Unreachable to prompt browsers to use TCP/HTTPS.
  - Expanded privacy-safe per-connection TCP breakdown (`txRst`, `rxRst`, `SYN`/`data`/`FIN` timeouts, top ports & packet-size buckets—never storing/logging IPs or domains), larger TX burst queues (`512` VPN / `384` engine) with critical-packet protection and A-MPDU/TX/RX agg still OFF by default, plus a live **Web Health (VPN HTTPS)** probe (`Google`, `YouTube`, `YouTube Search`, `Cloudflare Trace`) in **Advanced → Diagnostics** and **Copy report**.
- **v1.40 Core Preserved:**
  - App-wide glassmorphism UI (`GlassTheme.kt`), full untruncated connected SSID hero card, inline expandable Wi-Fi rows, Matrix 11-step startup checks, notification signal bars + Disconnect action, and bundled `mt7601u.bin` + license.

---

## Project Structure

```
.
├── KNOWN_GOOD.md                           # Frozen firmware uploader baseline & vendor_reset notes
├── README.md                               # Project documentation & known issues
├── CHANGELOG.md                            # Release notes & implementation details
├── docs/DEVELOPMENT.md                     # Bring-up Steps 1–17 engineering notes
├── reference/linux-mt7601u/                # Upstream Linux mt7601u reference driver
└── app/
    ├── build.gradle.kts                    # App config (versionCode 44, versionName "1.43", release signing)
    ├── release.keystore                    # Permanent RSA-2048 release keystore (alias "usbswitcher")
    ├── release.keystore.sha256             # Expected certificate SHA-256 verified in CI
    └── src/main/
        ├── AndroidManifest.xml             # USB host, VPN, overlay bubble, PackageInstaller receiver
        ├── assets/
        │   ├── mt7601u.bin                 # Bundled MT7601U firmware (45,412 B)
        │   └── LICENCE.ralink-a-mediatek-company-firmware
        ├── res/
        │   ├── drawable/                   # ic_wifi_signal_1..4, ic_wifi_signal_disconnected
        │   └── xml/                        # usb_device_filter.xml (incl. 0BDA:F179), file_paths.xml
        └── java/com/example/
            ├── MainActivity.kt             # Edge-to-edge host activity & installer hooks
            ├── update/
            │   ├── GitHubUpdateChecker.kt  # Wifi--only GitHub Releases checker, APK cache cleanup & installer
            │   ├── ApkInstallVerifier.kt   # Pre-install checks (size, SHA-256, cert, versionCode, storage) & error ranking
            │   └── ApkInstallStatusReceiver.kt # BroadcastReceiver for PackageInstaller session status callbacks
            ├── ui/
            │   ├── theme/                  # Color.kt, Theme.kt, GlassTheme.kt (GlassCard, GlassTopCard, GlassDialog)
            │   ├── HomeAndStartupUi.kt     # Auto-scrolling Matrix steps, Home hero, Dongle speed card & app tiles
            │   ├── UsbSwitcherScreen.kt    # Home / Tile Full Pages / Advanced shell, Step 1–17b cards & logs
            │   ├── SpeedPage.kt            # Dedicated Dongle speed test page, live meters, history & toggles
            │   ├── Mt7601uQuickConnectCard.kt # Inline expandable Wi-Fi list & frosted Hidden network dialog
            │   ├── DiagnosticsScreen.kt    # Web Health HTTPS probe, speed, TCP breakdown & agg switches
            │   ├── DebugSpeedScreen.kt     # Glassmorphic TX/RX/A-MPDU/AAAA/QUIC toggles & speed test
            │   ├── DongleInfoScreen.kt     # USB descriptor, ChipDriverFramework Stage-1 probe & lookup cache
            │   ├── Mt7601uAppsTab.kt       # Per-app VPN split-tunnel controls & live traffic stats
            │   └── SettingsScreen.kt       # Auto-update, floating signal bubble settings & APK cache clear
            └── usb/                        # MT7601U driver, VpnAppRoutingStore, FloatingSignalBubbleManager, VPN
```

---

## Build & Test

```bash
# Build debug APK
./gradlew :app:assembleDebug

# Run JVM + Robolectric unit tests (offline Robolectric cache)
JAVA_TOOL_OPTIONS="-Drobolectric.offline=true -Drobolectric.dependency.dir=/home/appuser/.m2/repository/org/robolectric/android-all-instrumented/16-robolectric-13921718-i7" ./gradlew :app:testDebugUnitTest
```

## How to Use

1. Open **USB Switcher**; the Matrix startup screen runs all 11 real checks (`ACCESS GRANTED`) or lets you tap **Skip** to jump straight to **Home**.
2. On startup (if enabled), the app checks `tohid2025-cell/Wifi-` GitHub Releases silently in the background; manual checks live under **Advanced → Settings → Check app updates**, and any available update or install state appears in one compact card under the Home dongle status.
3. Plug in your **MT7601U** dongle (`148F:2878` or `148F:7601`) over USB OTG and grant the Android USB permission prompt. (Plug in a Realtek `0BDA:F179` or another USB Wi-Fi dongle and open **Advanced → Dongle Info** to run Stage-1 inspection or see driver/firmware requirements.)
4. Tap **Scan** or **Connect** on **Home**—the Matrix bring-up overlay tracks live hardware readiness, then lets you expand any network row inline to connect and approve the Android VPN prompt.
5. Open **Advanced → Diagnostics** while connected to run **Check Web Health** (testing Google, YouTube, YouTube Search, and Cloudflare Trace over the VPN) and inspect TCP breakdown & AAAA/QUIC counters.

---

## Known Issues & Physical Phone Test Checklist

- **2.4 GHz 20 MHz only:** MT7601U hardware supports 2.4 GHz 802.11b/g/n channels 1–13 only (no 5 GHz).
- **Physical OTG & Update Verification (v1.43):**
  1. Verify Home displays two-layer frosted glass cards, the compact **Dongle speed** meter, and the 8 app tiles opening dedicated pages with back navigation.
  2. Open **Speed** tile → run **Dongle speed** test while VPN is active and verify test history updates & persists.
  3. Open **Apps** tile → switch between **All apps** / **Selected apps only**, toggle an app off VPN bypass, tap **Reconnect** if VPN is running, and confirm bypass traffic uses phone internet.
  4. Enable **Floating signal bubble** in **Settings** (grant overlay permission), connect, and confirm both notification and bubble show signal strength only (never the SSID).
