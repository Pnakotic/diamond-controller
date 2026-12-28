# Diamond Controller Android (`1.4.1`)

Diamond Controller is a standalone, zero-dependency Java 8 Android app (`minSdk 23`, `targetSdk 35`, `versionCode 22`, package `app.asx.adaptercheck`) for Mitsubishi ASX / RVR / Outlander Sport vehicles using the `8637A640`–`8637A647` / `8637A914`/`915`/`920` ETACS family over a Bluetooth Classic (SPP) ELM327 adapter.

It combines an interactive **ETACS Variant (172 fields) & Custom (40 fields)** coding editor with a full **Workshop, Diagnostics & Continuous Trip Telemetry Suite**: Continuous OBD-II (all supported PIDs) + GPS Trip Recorder with background Foreground Service, smart 10-second Ignition-OFF auto-stop, Local Trip Vault, native Route Heatmaps, and 5-format Trip Reports (Interactive HTML5, Vector PDF 1.4, Markdown, CSV, GPX 1.1); One-Tap Complete Vehicle Inspection Reports & standalone Multi-ECU Health Reports (PDF + HTML5 + Markdown + Text); Multi-ECU Health Scan + Per-Module DTC Clear; ELM327 Local Capability & Latency Bench Profiler; 1.8L DI-DC Diesel & Turbo Live Dashboard with Threshold Alerts & CSV logging; Emissions Drive-Cycle & Readiness Assistant; Mode `09` ECU Info; Battery/Cranking/Alternator Health Test; Backup Library with Direct Backup-to-Backup Diff & Cherry-Pick; and Local Diagnostic History.

## Build and test

Use **JDK 17 or 21** on Linux. From the repository root, run the pure-JVM tests without any hardware or Android SDK:

```sh
./android/test.sh
```

The JVM suite (`ProbeTest` + `VehicleTest`) uses in-memory streams and synthetic payloads to verify:
- ELM327 serial framing, echo stripping, out-of-sequence/incomplete prompt protection, and Adapter Bench local AT command profiling (`AdapterProfiler`).
- Stationary & voltage preflight gates, post-snapshot & pre-scan stationary rechecks, ISO-TP multi-frame assembly & segmented TX, KWP2000 SecurityAccess, trailer preservation, and fail-closed auto-backups (`Etacs`, `VehicleCheck`, `IsoTp`).
- Continuous Trip Recorder (`TripRecorder`, `TripSessionHost`, `TripReport`, `VehicleCheck.Mode.TRIP_RECORD`): 32 Mode `01` PIDs, two-tier fast/slow polling with stale-refresh invalidation, AS&G `0 RPM` safety, 10-second Ignition-OFF auto-stop (`NO DATA` / `CAN ERROR`, never misclassifying `7F 01 xx` ECU declines), exchange timeout watchdog, Bluetooth disconnect recovery, hybrid GPS+OBD dropout distance fusion, unique fresh GPS fix validation + teleport-spike/jitter filtering, elevation hysteresis, speedometer-vs-GPS offset %, per-interval ECU `01 5E` / explicit Mode `01 01` MAF fuel estimation, alert cooldown deduplication, strict 12,000-sample compaction, atomic `#DCTRIP-2` vault persistence & integrity checks, atomic SAF export caches, and all 5 export formats (privacy-first offline-vector HTML5, proportional-scale Vector PDF 1.4, Markdown, CSV, GPX 1.1 with B1S1/B1S2 DPF tags) with XSS & VIN-masking hardening (`#97–#122`).
- 4-step Vehicle Inspection & standalone Health Scan data completeness, native PDF 1.4 generation & xref validation (`PdfReportWriter`), HTML5/Markdown/Text formatting & freeze-frame rendering (`InspectionReport`), Multi-ECU KWP/UDS scan & per-module DTC clearing (`MultiEcuScan`), Mode `03`/`07`/`0A` & Mode `01 01`/`02` readiness (`ObdReadiness`, `ReadinessAssistant`), Mode `09` ECU info (`ObdVehicleInfo`), Battery cranking/alternator grading (`BatteryTest`), and Diesel threshold alerts + monotonic CSV logging (`SensorAlerts`, `LiveSessionLog`).
- CRC-16/X25 `.kon`/`.cuf` codec (`CodingFile`), Backup Library indexing, Direct Backup-to-Backup Diff & export isolation (`BackupLibrary`, `BackupDiff`), and SHA-256 vehicle-identity Diagnostic History (`DiagnosticHistory`).

The separate offline browser decoder/comparator has its own Node.js test suite:

```sh
node tools/etacs.test.cjs
```

### Build & sign APK

Install `zip`, **Android SDK Platform 35**, and **Build Tools 35.0.0**, set `ANDROID_HOME`, and run:

```sh
./android/build.sh
```

The script runs `./android/test.sh`, compiles all Java sources (`--release 8` / `-source 8 -target 8`), runs `d8`, aligns and signs `android/Diamond-Controller.apk` (v1/v2/v3), and verifies the APK signature and manifest metadata.

The build uses a temporary local test keystore unless `ASX_TEST_KEY` points to a persistent local keystore (with optional `ASX_STORE_PASS`, `ASX_KEY_PASS`, and `ASX_KEY_ALIAS`). Keep signing keys out of Git; switching keys requires uninstalling the older APK before installing.

### API-23 DEX compatibility check

Because `minSdk` is `23` (Android 6.0) without desugaring libraries, verify that no API-24+ `java.util` default methods, `Optional`, or `Stream` calls are emitted into the DEX:

```sh
"$ANDROID_HOME/build-tools/35.0.0/dexdump" -d android/Diamond-Controller.apk \
  | rg -n "java/util/(List|Map|Collection|Set|ArrayList|HashMap|LinkedHashMap)\.(sort|removeIf|getOrDefault|putIfAbsent|computeIfAbsent|forEach|replaceAll):|java/util/(Optional|stream/)"
```

Expected output: **0 matches**.

## What to verify on a test device (`1.4.0`)

1. **Continuous Trip Recorder & Trip Vault**:
   - Turn ignition ON / start engine, tap **Trip recorder (Continuous OBD + GPS)**, grant Precise Location (`ACCESS_FINE_LOCATION` + `ACCESS_COARSE_LOCATION`, plus Notifications on Android 13+), and drive a short route.
   - Lock the screen or switch to a navigation app and confirm the persistent notification stays active and updates live distance/speed.
   - Test a brief engine-off stop (AS&G / traffic light) to verify `0 RPM` does NOT terminate recording, then turn ignition OFF (or tap **Stop & Save** in-app or in the notification) and confirm auto-stop after ~10 s of ECU silence and automatic save to **Saved trips (Trip Vault)**.
   - Open the trip in **Saved trips**, switch heatmap metrics (`Vehicle speed`, `Boost (gauge)`, `Engine speed`, `Coolant`, `Catalyst / DPF temp`, `Fuel rail`, etc.) on the native route map, and export **Interactive HTML5** (verify offline vector default + opt-in OSM toggle), **Vector PDF**, **Markdown**, **CSV**, and **GPX 1.1**.
2. **Offline editor & Backup Library check (no car needed)**:
   - Open **Backup library** or **Inspect / edit offline** and load a `.cuf` or `.kon` backup. Confirm tapping any setting card opens the option picker, highlights modified settings, filters via search + **Show modified settings only**, and blocks editing/restoring damaged or unsupported-part files.
   - Use **Compare with another backup…** on two same-bank backups; verify **Copy results** and **Save text report** export only the compared pair without leaking unrelated open editor captures.
   - Switch **Theme: Auto / Dark / Light** and rotate the device to confirm retained diagnostic cards and active editor state survive cleanly.
3. **Adapter Bench Test (ignition OFF OK)**:
   - Run **Adapter bench test** on your paired ELM327 adapter. Verify latency (`min`/`avg`/`max` ms), `22` local `AT` command checks (including `ATCFC1`, `ATFCSD30000A`, `ATCAF0`, `ATR0`, and final `ATD` reset confirmation), and **Local Diagnostics** / **Local ETACS Write** grades.
4. **Complete Vehicle Inspection Report & Multi-ECU Scan**:
   - Park with parking brake ON, ignition ON, engine OFF (`0 rpm`, `0 km/h`). Run **Inspection report** and verify all 4 steps (Mode `09` + IPT ratios, Multi-ECU Health Scan including silent/unscanned modules, Emissions Readiness & Freeze Frame, Engine Snapshot + supported PIDs), masked VIN, **Export report (PDF / HTML / Markdown)…**, and **Compare health scan with history…**. Also run standalone **Health scan** and verify **Export health report (PDF / HTML / Markdown)…**.
5. **Live 1.8L DI-DC Diesel Telemetry & Drive-Cycle Readiness Assistant**:
   - Run **Live sensors → 1.8L DI-DC Diesel & Turbo** with engine idling/warm; verify 2-column sensor cards, inline sparklines, `Min · Avg · Max` stats, threshold alert badges, post-stop summary card, and **Export live CSV log**.
   - Run **Drive-cycle assist** to confirm live Mode `01 01` monitor status badges, warm-ups/distance since clear, and clean `STOPPED` finalization when tapping Stop.
6. **Baseline ETACS read & fail-closed backups**:
   - With ignition ON, engine OFF, and battery `11.5–15.5 V`, run **Read ETACS Variant + Custom** and save both **Variant (`.kon`)** and **Custom (`.cuf`)** backups.
7. **Custom (`3B B2`) & Variant (`3B B0`) writes, Restore & DTC clear**:
   - Stage a single Custom change (e.g. `Auto fold mirror` → `Not Auto`), tap **Write Custom changes to car**, review the staged diff dialog, confirm `Auto-backup saved · Downloads/DiamondController/auto-….cuf` and read-back verification, and test the physical function.
   - Only write Variant changes after saving both `.kon` and `.cuf` backups; confirm live pre-write auto-backup, `11 01` ETACS reboot, post-reboot Variant read-back, and Custom `.cuf` restore prompt.
   - Verify **Restore backup (`.kon` / `.cuf`)** rejects corrupted CRC/copy files and auto-backs up live ECU state first. Use **Clear ETACS DTCs** (`14 FF 00`) or per-module Clear from Health Scan cards if any transient coding DTC appeared.

Keep vehicle reports, VINs, signing keys, and `.kon`/`.cuf` backups private and out of Git.
