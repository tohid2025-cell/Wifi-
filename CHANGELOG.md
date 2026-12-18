# Changelog

All notable changes to **USB Switcher** (no-root Android MT7601U driver + `VpnService`) are documented in this file.

---

## [1.43] - 2026-12-18

### Added & Improved — Glass UI, Tile Home Layout, Dongle Speed Page, Per-App VPN Control & Signal Bubble
- **Layered iOS-Style Glass UI & Tiles Navigation (`GlassTheme.kt`, `HomeAndStartupUi.kt`, `UsbSwitcherScreen.kt`, `Mt7601uQuickConnectCard.kt`):**
  - Added two-layer glassmorphism (`GlassCard` bottom layer + `GlassTopCard` elevated top layer + `GlassDialog` modal container) with RenderEffect blur on Android 12+ (`API 31+`) and frosted translucent fallback on Android 7–11, subtle inner specular highlights, hairline gradient borders, and mesh gradient background across screens and dialogs.
  - Redesigned **Home** to feature the top dongle/Wi-Fi status hero card, a compact live **"Dongle speed"** meter, an app-style tile grid (**Speed**, **Apps**, **Diagnostics**, **Update**, **Dongle Info**, **Settings**, **Driver Lab**, **Speed Debug**) that opens dedicated full in-app pages with back navigation (`TopAppBar` back + `BackHandler`), and the Quick Connect Wi-Fi scanner.
- **Dedicated Dongle Speed Page & Test History (`SpeedPage.kt`, `SpeedDebugConfig.kt`, `SpeedTestRunner.kt`, `DebugSpeedScreen.kt`):**
  - Renamed and scoped throughput UI clearly as **"Dongle speed"** (`Mt7601uVpnController.currentVpnNetwork()`), keeping throughput tied exclusively to dongle VPN traffic.
  - Added a dedicated full **SpeedPage** with live RX/TX meters, interactive Start/Stop test runner, test target URL selector, persistent test **History** (`MAX_SPEED_TEST_HISTORY = 20`, retained across counter resets) with Clear action, and expandable driver speed toggles.
- **Per-App VPN Split-Tunnel Control (`VpnAppRoutingStore.kt`, `Mt7601uVpnService.kt`, `Mt7601uAppsTab.kt`, `UsbSwitcherViewModel.kt`):**
  - Replaced `All apps` vs `Selected apps only` VPN routing controls cleanly inside the **Apps** screen with app launcher icons, search filter, per-app switches (dongle VPN vs phone network bypass via `VpnService.Builder.addAllowedApplication` / `addDisallowedApplication`), self-app protection, persistent preferences, and an inline Reconnect banner when changes require VPN restart.
- **Signal-Only Notification & Floating Signal Bubble (`BackgroundPersistencePrefs.kt`, `Mt7601uSessionService.kt`, `FloatingSignalBubbleManager.kt`, `SettingsScreen.kt`, `AndroidManifest.xml`):**
  - Updated the persistent foreground notification to show **only** signal strength (`Very close` `-30..-50`, `Good` `-51..-65`, `Medium` `-66..-75`, `Weak` `< -75` dBm), signal bar icon, VPN status, live RX/TX Mbps, and Disconnect action—never the Wi-Fi SSID.
  - Added an optional edge-snapping draggable floating signal bubble (`SYSTEM_ALERT_WINDOW`, green/yellow/red ring + dBm/bars, never SSID) with guided overlay permission & MIUI/HyperOS pop-up settings controls inside **Settings**.
- **USB Detach Diagnostics & Scan Restore Warnings (`FailureDiagnosticsEngine.kt`, `Mt7601uPassiveScanner.kt`, `Mt7601uActiveScanner.kt`):**
  - Prioritized `"Insufficient USB OTG power, loose connector, or faulty OTG cable"` (`usb_otg_power_cable`, `HIGH`) as cause `#1` whenever `"USB DETACHED"` or detach-linked `controlTransfer ret=-1` / `ENODEV` appears, suppressing misleading `mcu_timeout`, `calibration_converge_fail`, and `dongle_needs_replug` causes.
  - Downgraded `MAC_SYS_CTRL` cleanup verify failure in Step 12/13 due to USB detach to a non-fatal warning (`detachWarning` / `USB_DETACHED_IN_FINALLY`).
- **Auto-Scrolling Step Lists & Update APK Cache Cleanup (`HomeAndStartupUi.kt`, `GitHubUpdateChecker.kt`, `SettingsScreen.kt`, `UsbSwitcherViewModel.kt`):**
  - Switched startup and bring-up step overlays to `LazyColumn` with automatic scroll-to-latest-step tracking so the bottom step card never clips or scrolls off-screen.
  - Added automatic deletion of `cacheDir/apk_updates` on app startup, install completion, and install/download failure, plus a live cache size indicator & **Clear** button in **Settings**.

### Version, Tests & Docs
- Bumped `versionCode` to `44` and `versionName` to `"1.43"` (preserving `applicationId`, keystore, and working MT7601U driver/VPN pipeline).
- Updated and expanded unit/Robolectric tests (`ExampleRobolectricTest.kt`, `BackgroundPersistenceTest.kt`, `FailureDiagnosticsEngineTest.kt`, `GitHubUpdateCheckerTest.kt`, `Mt7601uPassiveScannerTest.kt`, `Mt7601uActiveScannerTest.kt`, `VpnAppRoutingTest.kt`, `SpeedTestHistoryTest.kt`), `README.md`, and `CHANGELOG.md`.

---

## [1.42] - 2026-12-18

### Fixed & Improved — Permanent Release Signing, Single-Repo Auto-Update & `PackageInstaller` Diagnostics
- **Single-Repo Auto-Update (`GitHubUpdateChecker.kt`, `SettingsScreen.kt`, `ChipDriverFramework.kt`):** Restricted GitHub Releases update checks strictly to **`tohid2025-cell/Wifi-`** (removed `tohid2025-cell/Wifi-2.0`).
- **Permanent Release Keystore & CI Guardrail (`app/release.keystore`, `keystore.properties`, `app/release.keystore.sha256`, `app/build.gradle.kts`, `.github/workflows/build-apk.yml`):**
  - Generated permanent RSA-2048 release keystore (alias `usbswitcher`, validity `10000` days, SHA-256 `FA:3E:80:DF:63:92:93:15:CF:44:82:D1:41:7E:5B:04:88:0E:66:31:19:1C:30:DB:DD:A3:C9:11:9B:15:55:34`).
  - Configured `app/build.gradle.kts` `signingConfigs.release` and `.github/workflows/build-apk.yml` to build, verify, commit, and release signed release APKs (eliminating ephemeral-key signature conflicts across future in-app updates).
  - Added a CI verification step that fails the build if `app/release.keystore` is missing or its SHA-256 certificate fingerprint differs from `app/release.keystore.sha256`.
- **`PackageInstaller` Session API & Pre-Install Verification (`ApkInstallVerifier.kt`, `ApkInstallStatusReceiver.kt`, `AndroidManifest.xml`, `UsbSwitcherViewModel.kt`, `FailureDiagnosticsEngine.kt`):**
  - Replaced legacy `ACTION_VIEW` installs with Android's `PackageInstaller.Session` API and `ApkInstallStatusReceiver`, handling `STATUS_PENDING_USER_ACTION`, `STATUS_SUCCESS`, `STATUS_FAILURE_CONFLICT`, `INCOMPATIBLE`, `INVALID`, `STORAGE`, `BLOCKED`, and `ABORTED`.
  - Added pre-install verification before committing sessions: `canRequestPackageInstalls()`, downloaded file size vs release asset size, published SHA-256 digest when present, signing certificate SHA-256 comparison against the installed app (exact `"Signed with a different key. Uninstall once, then install; later updates work in-app"` prompt on mismatch), `versionCode` strictly higher check, and free internal storage check (`StatFs`).
  - Ranked APK install failure causes strictly by captured evidence (`ApkInstallDiagnostics` + `FailureDiagnosticsEngine`) and suppressed `"Install unknown apps"` causes whenever `canRequestPackageInstalls()` is `true`.
- **Update Panel UI Polish (`HomeAndStartupUi.kt`, `UsbSwitcherScreen.kt`):**
  - Consolidated Home/Advanced banners into **one small update card** (`HomeCompactUpdateCard`) directly beneath the dongle status card, displaying `"Updated to vX"` after an upgrade and clearing stale error panels immediately upon success.

### Version, Tests & Docs
- Bumped `versionCode` to `43` and `versionName` to `"1.42"` (preserving `applicationId = "com.aistudio.usbswitcher.mtkxqp"`).
- Updated `GitHubUpdateCheckerTest.kt` (single-repo check, certificate signature comparison, version comparison, pre-install verification, `PackageInstaller` failure ranking, and `"Updated to v1.42"` state), `FailureDiagnosticsEngineTest.kt`, `ExampleRobolectricTest.kt`, `README.md`, and `CHANGELOG.md`.

---

## [1.41] - 2026-12-18

### Fixed — Silent Updater, Domain-Filtered Failure Causes & UI Polish
- **Silent Background Auto-Update Check (`GitHubUpdateChecker.kt`, `UsbSwitcherViewModel.kt`, `SettingsScreen.kt`):** Background startup release checks never surface failure banners or popups on **Home**. Errors on background startup appear only as a compact dismissible inline note inside **Advanced → Settings**, while the full `"Possible Causes"` breakdown opens only inside `GitHubUpdateDialog` on manual check or APK download/install failure.
- **Domain-Filtered Failure Diagnostics (`FailureDiagnosticsEngine.kt`):** Added `DiagnosticDomain` (`UPDATE_CHECK`, `APK_INSTALL`, `USB_STAGE1`, `WIFI_STEP_OR_LINK`). Offline/DNS update errors list only network causes (never `"Install unknown apps"` and never MT7601U RF/TX register noise such as `rate_ctl=0x4007`); `"Install unknown apps"` appears only for `APK_INSTALL`.
- **USB Descriptor Sanitization & Home Layout (`UsbModels.kt`, `DongleHistoryRepository.kt`, `HomeAndStartupUi.kt`, `Mt7601uQuickConnectCard.kt`):** Added `sanitizeUsbDescriptorText()` across live USB product/manufacturer summaries and stored dongle history to eliminate garbled `"Љ"` (`U+0409`) / replacement glyphs on `148F:2878` cards, moved `"Wi-Fi Networks (N)"` onto its own full-width header row above **Hidden network** and **Scan**, and removed the duplicate green `"Connected"` banner below the top hero card.

### Added — Matrix Scan/Connect Overlay, Web Networking Fixes & Live Web Health
- **Matrix Bring-Up Overlay (`BringupMatrixOverlay` in `HomeAndStartupUi.kt`, `UsbSwitcherScreen.kt`, `UsbSwitcherViewModel.kt`):** Tapping **Scan** or **Connect** displays a frosted Matrix overlay sliding up real hardware init steps (`ACCESS GRANTED` / `ACCESS DENIED`, Retry/Close on error, auto-dismiss on completion) with zero fake delays.
- **Web Loading & IPv6/DNS/QUIC Fixes (`Mt7601uVpnPackets.kt`, `Mt7601uVpnService.kt`, `Mt7601uSessionEngine.kt`, `SpeedDebugConfig.kt`, `DebugSpeedScreen.kt`):**
  - Switched bidirectional TCP MSS clamping to `effectiveTcpMssForMtu(mtu)` (`1320` at MTU `1400`, `1420` at MTU `1500`).
  - Enabled DNS `AAAA` (`QTYPE=28`) suppression by default (`blockDnsAaaaEnabled = true`): immediately replies empty `NOERROR` on TX `AAAA` queries and strips stray `AAAA` answers on RX DNS responses with recomputed IPv4/UDP checksums.
  - Added optional QUIC (`UDP 443`) fallback toggle (`dropQuicUdp443 = false` default) injecting ICMP Type 3 Code 3 Port Unreachable.
  - Raised non-aggregated burst queue capacities (`512` VPN / `384` session engine, `640` buffer pool) while keeping `txAggregationEnabled`, `rxAggregationEnabled`, and `ampduAggregationEnabled` OFF by default (`false`).
  - Expanded privacy-safe TCP failure tracking (`txRst`, `rxRst`, `SYN`/`data`/`FIN` timeouts, top failing ports & packet size buckets—never logging IPs or domains).
- **Web Health Probe (`DiagnosticsEngine.kt`, `DiagnosticsScreen.kt`):** Added a dongle-bound HTTPS **Check Web Health** card testing `Google`, `YouTube`, `YouTube Search`, and `Cloudflare Trace` in **Advanced → Diagnostics** and **Copy report**.
- **RTL8188FTV Stage-1 Refinements (`ChipDriverFramework.kt`):** Added optional read-only `REG_EFUSE_CTRL (0x0030)` probe and scoped `0BDA:F179` Stage-1 error reports to `DiagnosticDomain.USB_STAGE1`.

### Version, Tests & Docs
- Bumped `versionCode` to `42` and `versionName` to `"1.41"` in `app/build.gradle.kts`.
- Updated `README.md`, `CHANGELOG.md`, `ExampleRobolectricTest.kt`, and added unit tests across `FailureDiagnosticsEngineTest.kt`, `GitHubUpdateCheckerTest.kt`, `DongleHistoryRepositoryTest.kt`, `Mt7601uVpnPacketsTest.kt`, `DiagnosticsAndTxQueueTest.kt`, and `ChipDriverFrameworkTest.kt`.

---

## [1.40] - 2026-12-18

### Added — Dual-Repo GitHub Releases Auto-Updater & APK Installer (`GitHubUpdateChecker.kt`, `AndroidManifest.xml`, `file_paths.xml`, `SettingsScreen.kt`)
- **Dual-Repository Version Resolution:** Queries GitHub Releases API (`releases/latest`) across **both** `tohid2025-cell/Wifi-` and `tohid2025-cell/Wifi-2.0`, parses semver tags and `versionCode` hints, picks the newest candidate, compares strictly against the installed APK (`BuildConfig.VERSION_CODE` / `VERSION_NAME`), and only notifies (`"Update available vX"`) when strictly newer.
- **Direct APK Download & Installation:** Added `ApkUpdateInstaller` with progress tracking, `REQUEST_INSTALL_PACKAGES` manifest permission + runtime `"Allow from this source"` check (`Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES`), and `FileProvider` (`apk_updates/` via `res/xml/file_paths.xml`).
- **Auto-Update Controls & Error Handling:** Added an **Auto-check GitHub releases on start** toggle and manual **Check app updates** card in **Advanced → Settings**, with graceful handling for offline states and HTTP `403`/`429` API rate limits.

### Added — Ranked Failure Diagnostics Engine (`FailureDiagnosticsEngine.kt`, `GlassTheme.kt`, `CompactLogProcessor.kt`)
- Added `FailureDiagnosticsEngine.analyze()` across 13 failure families (WPA2 MIC/wrong password, MCU timeouts, `0x8000` / `COM_REG0` firmware boot errors, USB/OTG brownouts & loose cables, `148F:2878` storage replug state, weak RSSI, router band/security mismatches, BBP/RF/RXDC calibration convergence, DHCP/ARP timeouts, GitHub rate limits, offline/DNS, unknown-app installer blocks, and USB permission / Stage-1 stub errors) ranked `HIGH` / `MEDIUM` / `LOW` with suggested fixes and register/log evidence.
- Automatically captures diagnostics on failed steps, calibrations, connections, Stage-1 probes, or update checks, renders `FailureDiagnosticsCard` on UI screens, and appends `=== FAILURE DIAGNOSTICS REPORT ===` to **Copy Summary** and **Dongle Info → Copy report** (never leaking Wi-Fi passphrases).

### Added — Multi-Dongle Driver Framework & Realtek `0BDA:F179` Stage-1 Stub (`ChipDriverFramework.kt`, `DongleInfoScreen.kt`, `usb_device_filter.xml`)
- Introduced `WifiChipDriver` and `ChipDriverRegistry`: wraps the MT7601U stack passively (`Mt7601uChipDriver`, `FULL`) without changing any MT7601U driver, auth/assoc, WPA2, reconnect, `FirmwareLoaderKnownGood.kt`, TX/RX, or VPN behavior.
- Added `Rtl8188ftvStubDriver` for `0BDA:F179` (Realtek RTL8188FTV / RTL8188FU) and registered `0BDA:F179` in `usb_device_filter.xml`: validates expected bulk endpoints (`IN` + `2x OUT`) and performs read-only EP0 register reads (`REG_SYS_CFG 0x00F0`, `REG_CR 0x0100`, `REG_MACID 0x0610`) with a **Run Stage-1 Probe** action in **Dongle Info** (scan/connect/TX/RX remain disabled).
- Displays detected chip stage, endpoint inspection, required firmware, step-by-step bring-up checklists for unsupported chips, and a future GitHub chip manifest/firmware URL architecture hook (disabled by default).

### Changed — App-Wide Glassmorphism UI & Decluttered Home (`Color.kt`, `Theme.kt`, `GlassTheme.kt`, `HomeAndStartupUi.kt`, `Mt7601uQuickConnectCard.kt`, `UsbSwitcherScreen.kt`, `DiagnosticsScreen.kt`, `DebugSpeedScreen.kt`, `Mt7601uAppsTab.kt`)
- Applied `GlassMeshBackground`, translucent frosted `GlassCard` / `GlassSurface` containers, luminous hairline gradient borders, and translucent dark `Theme.kt` surfaces across every screen and dialog.
- Simplified **Home** to status hero card, inline expandable Wi-Fi list, and Speed card while keeping logs, diagnostics, Step 1–17b manual controls, Dongle Info, Apps Firewall, and Settings under **Advanced**.
- Upgraded the top of **Home** (`HomeConnectedHeroCard`) to display the **full connected Wi-Fi SSID (untruncated)** plus **signal dBm**, **channel**, **link speed / PHY mode**, **IPv4 address**, and **VPN status**.
- Replaced always-visible SSID/password boxes on **Home** with `ExpandableScannedNetworkRow`: tapping a scanned network smoothly expands only that row inline to reveal the password input, Save credentials switch, and Connect button, plus a **Hidden network** modal trigger.

### Version, Tests & Docs
- Bumped `versionCode` to `41` and `versionName` to `"1.40"` in `app/build.gradle.kts`.
- Updated `README.md`, `CHANGELOG.md`, and `ExampleRobolectricTest.kt`; added unit tests `GitHubUpdateCheckerTest.kt`, `FailureDiagnosticsEngineTest.kt`, and `ChipDriverFrameworkTest.kt`.

---

## [1.39] - 2026-12-17

### Fixed — TX/RX Bottlenecks, USB TX Failures, Queue Drops & Ping
- **Aggregation Defaults Unchanged (OFF):** Kept `txAggregationEnabled`, `rxAggregationEnabled`, and `ampduAggregationEnabled` OFF by default (`false`) and preserved `AdaptiveSessionRateController` thresholds and `FirmwareLoaderKnownGood.kt`.
- **Increased Async USB URB Concurrency & Queue Depth (`Mt7601uSessionEngine.kt`, `Mt7601uVpnService.kt`):** Raised `TX_URB_IN_FLIGHT_COUNT` (`4 → 16`), `TX_VO_URB_IN_FLIGHT_COUNT` (`2 → 8`), `TX_QUEUE_CAPACITY` / `TX_URGENT_QUEUE_CAPACITY` (`64/96 → 128/128`), and parallel RX URB pool (`8/48 → 12/64`) so non-aggregated TCP/UDP bursts no longer block `mt7601u-tx-drain` on full URB pools.
- **Reduced EP0 `ctrlLock` Contention:** Adjusted `statScheduler` `MT_TX_STAT_FIFO` polling from `15 ms` (16 reads) to `30 ms` (24 reads).
- **Hardware EDCA AC0 TXOP Burst:** Saved, configured (`0x1300` TXOP `0x60`, matching `reference/linux-mt7601u/tx.c`), and cleanly restored `MT_EDCA_CFG_AC0` across associate/disconnect/cleanup.
- **Eliminated Hot-Path Per-Packet Allocations:** Added `cachedVpnLinkInfo` caching in `Mt7601uSessionEngine.currentVpnLinkInfo()`, switched `Mt7601uVpnService.startTunWorkerThreads()` to a `16 KB` TUN read buffer + zero-copy `resolveIpv4DestMacFromPacket()`, hoisted `CsumEvalCollector` out of the RX segment loop, and reused static `IV_SHIFTS_PROTECTED`/`IV_SHIFTS_NONE` arrays in `Mt7601uSessionFrames.parseSessionRxBuffer()`.

### Added — Matrix Startup Screen (11 Real Checks)
- **Matrix Rain Canvas (`HomeAndStartupUi.kt`):** Added battery-safe falling green Matrix code rain behind startup cards; animation stops immediately when startup completes or when **Skip** is tapped.
- **11 Real Startup Steps (`UsbSwitcherViewModel.kt`):** Replaced the 4 simulated-delay steps with 11 zero-delay real checks (`USB Host`, `mt7601u.bin`, `License`, `Android Keystore Vault`, `Per-App Firewall`, `Chip Catalog & History`, `USB Bus Scan`, `Aggregation/MTU Policy`, `Notification Channel & Persistence`, `MT7601U MCU COM_REG0 Probe`, `VPN Bridge`) with **`ACCESS GRANTED`** (green) / **`ACCESS DENIED`** (red) pills and **Retry** on error.

### Added — Dynamic Notification Signal Bars & Disconnect Action
- Added monochrome status bar vector icons (`ic_wifi_signal_1`..`4` and `ic_wifi_signal_disconnected`) in `app/src/main/res/drawable/`.
- Extracted live AP RSSI from RXWI (`rxwiOffset + 10/17/18`) during active Beacon and unicast Data RX (`Mt7601uSessionFrames.kt` / `Mt7601uSessionEngine.kt`), mapped via `BackgroundPersistencePolicy.signalBarsForRssi()`, and updated `Mt7601uSessionService` to show 1–4 signal bars while connected, crossed Wi-Fi when disconnected/connecting, network name, speed, and a **Disconnect** action button.

### Changed — Dark UI Polish, Docs & Version Bump
- Refined Home layout spacing (`16.dp` grid), card badges, and `>= 48.dp` touch target compliance across `HomeAndStartupUi.kt` and `Mt7601uQuickConnectCard.kt`, keeping technical controls in **Advanced**.
- Bumped `versionCode` to `40` and `versionName` to `"1.39"` in `app/build.gradle.kts`, updated `README.md` / `CHANGELOG.md`, and expanded unit/Robolectric tests.

---

## [1.38] - 2026-12-17

### Changed — Speed & USB Stability Fix
- **Aggregation Defaults Set to OFF:** Changed `txAggregationEnabled`, `rxAggregationEnabled` (new independent setting in `SpeedDebugConfig.kt`), and `ampduAggregationEnabled` to default `false`, decoupled RX DMA aggregation (`MT_USB_DMA_CFG`) from the TX aggregation flag in `Mt7601uSessionEngine.kt`, and added an **RX USB Aggregation** switch in **Diagnostics** and **Speed Debug**.
- **Eliminated `~105 ms` Queue Latency & USB TX Fails:** Reduced `TX_QUEUE_CAPACITY` from `192` to `64` and urgent priority queue capacity from `256` to `96` (`criticalOverflowSlack = 128`) in both `Mt7601uSessionEngine.kt` and `Mt7601uVpnService.kt`, removed artificial `LockSupport.parkNanos(...)` spin/enqueue sleeps, increased async TX URB pool wait (`120 ms` -> `1200 ms`) without mixing sync `bulkTransfer()` onto the active async endpoint, and ignored shutdown URB cancellations in `usbTxFailureCount`.
- **Rate Controller Stability:** Updated `AdaptiveSessionRateController.onTxStat` (`Mt7601uSessionFrames.kt`) to ignore non-STA WCID entries (`wcid != 1`) under strict packet-ID matching, allow clean high-OFDM recovery, and cap exponential recovery backoff to 32 ACKs.

### Fixed — Speed Test Accuracy
- **Connected Dongle + VPN Gate & Binding:** `SpeedTestRunner.kt` and `DiagnosticsEngine.kt` now require an active dongle session and active `VpnService` `Network` (`Mt7601uVpnController.currentVpnNetwork()`) and bind HTTP connections directly to that VPN `Network` (`vpnNetwork.openConnection(url)`).
- **Server-Confirmed Upload Counting:** Replaced pre-flush chunked upload counting with fixed `128 KB` POST batches that flush, await `conn.responseCode`, and count bytes **only** on HTTP `200..299` responses (fixing inflated `~258 Mbps` socket-buffer readings).
- **fast.com Cross-Check:** Added **Open fast.com** buttons on **Home** (`HomeSpeedCard`) and **Speed Debug**.

### Added — Bundled Firmware & License
- Bundled `mt7601u.bin` (`45,412` B) and `LICENCE.ralink-a-mediatek-company-firmware` inside `app/src/main/assets/`.
- Added `Mt7601uFirmwareStorage.loadBundledOrCachedFirmware()` and `loadBundledLicenseText()` in `Mt7601uFirmwareManager.kt` and wired startup/runtime firmware checks in `UsbSwitcherViewModel.kt` so no manual download is required.

### Changed — UI Cleanup & Unified Dark Theme
- Enforced a consistent dark Material 3 palette across `Theme.kt`, `res/values/themes.xml`, and `MainActivity.kt` (`SystemBarStyle.dark`).
- Added `StartupInitScreen` (`HomeAndStartupUi.kt`) where each real startup initialization step (`USB Host & Device Scan`, `MT7601U Firmware & License`, `Encrypted Vault & Preferences`, `Driver & Tunnel Readiness`) slides up with spinner -> green check or red error + **Retry**, then transitions automatically to **Home**.
- Simplified top-level navigation to **Home** (status, Wi-Fi list, password, Connect/Disconnect, live speed + speed test + fast.com) and **Advanced** (Controls & Logs, Diagnostics, Speed Debug, Dongle Info, Apps Firewall, Settings).

### Version & Docs
- Bumped `versionCode` to `39` and `versionName` to `"1.38"` in `app/build.gradle.kts`.
- Updated `README.md`, `CHANGELOG.md`, and `ExampleRobolectricTest.kt`.

---

## [1.37] - Baseline Imported from `Wifi-`
- Added 802.11n A-MPDU / Block Ack (`ADDBA`/`DELBA`) support, unmetered VPN capabilities, RFC 4443 ICMPv6 fail-fast, Channel 1–13 active scan, Open Wi-Fi one-tap connect, and per-connection diagnostics counters.
- Legacy pre-rebase `v1.34` history from `Wifi-2.0` preserved on git branch `old-v1.34`.
