# Diamond Controller Android (`1.5.1`)

Diamond Controller is a standalone, zero-dependency Java 8 Android app (`minSdk 23`, `targetSdk 35`, `versionCode 24`, package `app.asx.adaptercheck`) for Mitsubishi ASX / RVR / Outlander Sport vehicles using the `8637A640`–`8637A647` / `8637A914`/`915`/`920` ETACS family over a Bluetooth Classic (SPP) ELM327 adapter.

It combines an interactive **ETACS Variant (172 fields) & Custom (40 fields)** coding editor with a full **Workshop, Enhanced Mode 21 Diagnostics & Continuous Trip Telemetry Suite**: Read-Only **4N13 Enhanced Mode 21** scanner & live byte/bit-diff watch (`7E0 → 7E8`); Read-Only **ETACS Live Data List (`21 xx`)** switch/input monitor & **Companion Body Modules** snapshot (Meter, A/C, TPMS, ABS/ASC); Continuous OBD-II (32 PIDs) + GPS Trip Recorder with background Foreground Service, 10-second Ignition-OFF auto-stop, `#DCTRIP-3` Trip Vault with Notes/Tags, interactive pinch-zoom/pan/tap-to-inspect Route Heatmaps with RFC 9111 HTTP-compliant opt-in OSM tile caching, Multi-Trip Trends & DPF Regen Analytics, portable `.zip` Vault Backup/Restore, 5-format Trip Reports (with embedded offline OSM map & fixed-slot timeline HUD in HTML5) plus **one-tap compressed All-Files Trip Report `.zip` bundles**; One-Tap Complete Vehicle Inspection Reports & standalone Multi-ECU Health Reports (PDF + HTML5 + Markdown + Text); Multi-ECU Health Scan + Per-Module DTC Clear; ELM327 Local Capability & Latency Bench Profiler; 1.8L DI-DC Diesel & Turbo Live Dashboard; Emissions Drive-Cycle & Readiness Assistant; Mode `09` ECU Info; Battery/Cranking/Alternator Health Test; Backup Library with Direct Backup-to-Backup Diff & Cherry-Pick; and Local Diagnostic History.

## Build and test

Use **JDK 17 or 21** on Linux. From the repository root, run the pure-JVM tests without any hardware or Android SDK:

```sh
./android/test.sh
```

The JVM suite (`ProbeTest` + `VehicleTest`, Sections 1–37) uses in-memory streams and synthetic payloads to verify:
- ELM327 serial framing, case-insensitive `ATRV` parsing, MAC redaction, echo stripping, out-of-sequence/incomplete prompt protection, and Adapter Bench local AT command profiling (`AdapterProfiler`).
- Stationary & voltage preflight gates, post-snapshot & pre-scan stationary rechecks, ISO-TP multi-frame assembly (including general `ATD1` DLC `1..8`, headerless Mode `21` replies, and `7F xx 78` ResponsePending), segmented TX, formatting-recovery safety, KWP2000 SecurityAccess, trailer preservation, `7F 11 78` reboot tolerance, honest `uncertain` write outcomes, and fail-closed auto-backups (`Etacs`, `VehicleCheck`, `IsoTp`).
- Read-only 4N13 Enhanced Mode `21` diagnostics (`EnhancedEngineScan`) and ETACS Live Data / Companion Body Modules (`EtacsLiveData`): curated & full `21 00–FF` sweeps, ISO-TP multi-frame assembly, NRC & extended-session fallback with guaranteed `10 01`/`10 81` cleanup, coding-block (`21 B0`/`21 B2`) exclusion, atomic per-cycle staging, compact per-bit toggle detection, cooperative Stop vs transport-error `interrupted` reporting, and VIN-masked report export.
- Continuous Trip Recorder, Interactive Map, Tile Cache & Trip Vault (`TripRecorder`, `TripSessionHost`, `TripReport`, `MapProjection`, `TileCacheCore`, `TripTrends`, `TripVaultArchive`, `RetainedDiagnostics`): 32 Mode `01` PIDs, two-tier fast/slow polling, AS&G `0 RPM` safety, 10-second Ignition-OFF auto-stop, 3-fix GPS teleport re-anchoring under faster OBD polling, accurate unclassified-time speed accounting across intermittent OBD speed dropouts, `#DCTRIP-3` notes & tags atomic updates (backward-compatible with `#DCTRIP-1`/`#DCTRIP-2`), interactive pan/zoom/hit-test projection, synchronized RFC 9111 `TileCacheCore` (`diskLock`, post-fetch opt-out recheck, `Expires` & multi-line `Cache-Control` compliance, 200/304 `no-store` eviction), multi-trip fuel economy & DPF regeneration interval analytics, hardened `.zip` Vault export/import (exact manifest budget reservation, post-validation manifest reconciliation, EOCD check, zip-slip rejection & `tripId` deduplication), atomic 5-file Trip Report `.zip` bundles, HTML5 fixed-slot HUD & clamped `lat2y`/tile retry, and rotation-safe retained async exports + active streaming ZIP protection.
- 4-step Vehicle Inspection & standalone Health Scan data completeness, native PDF 1.4 generation & xref validation (`PdfReportWriter`), HTML5/Markdown/Text formatting & freeze-frame rendering (`InspectionReport`), Multi-ECU KWP/UDS scan & per-module DTC clearing (aborting on unresolved `7F 10 78` or mismatched `50 xx`, `MultiEcuScan`), Mode `03`/`07`/`0A` & Mode `01 01`/`02` readiness (`ObdReadiness`, `ReadinessAssistant`), Mode `09` ECU info (`ObdVehicleInfo`), Battery cranking/alternator grading (`BatteryTest`), and Diesel threshold alerts + monotonic CSV logging (`SensorAlerts`, `LiveSessionLog`).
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

Because `minSdk` is `23` (Android 6.0) without desugaring libraries, verify that no API-24+ `java.lang` / `java.util` default methods, `Base64`, `Optional`, `Stream`, or `java.util.function` calls are emitted into the DEX:

```sh
"$ANDROID_HOME/build-tools/35.0.0/dexdump" -d android/Diamond-Controller.apk \
  | rg -n "java/lang/(Double|Float)\.isFinite:|java/util/Base64;|java/util/(List|Map|Collection|Set|ArrayList|HashMap|LinkedHashMap)\.(sort|removeIf|getOrDefault|putIfAbsent|computeIfAbsent|forEach|replaceAll):|java/util/(Optional|stream/|function/)"
```

Expected output: **0 matches**.

## What to verify on a test device (`1.5.1`)

1. **4N13 Enhanced Mode `21` & ETACS / Body Live Data (read-only)**:
   - With ignition ON, run **4N13 Enhanced PIDs → Curated 4N13 Diesel Snapshot** or **4N13 Live Byte/Bit Watch**; press clutch, brake, or accelerator pedal and confirm changed bytes/bits highlight live (`Δ B[i]: xx→yy`), cooperative Stop finishes cleanly without a transport-error banner, and VIN-masked `.txt` export succeeds.
   - Run **ETACS & Body Live → ETACS Live Switch & Input Monitor**; open a door or flip lights/wiper stalk and confirm live bit toggles appear in real time while `21 B0`/`21 B2` coding blocks remain excluded. Also run **ETACS & Body Modules Snapshot** to inspect ETACS, Combination Meter, A/C, TPMS, and ABS/ASC responses.
2. **Continuous Trip Recorder, Interactive Map, HTML5 Report, All-Files Bundle, Trends & `.zip` Vault**:
   - Record a short OBD + GPS trip, open it in **Saved trips (Trip Vault)**, and verify **pinch-to-zoom (`1x–8x`)**, **drag panning**, **double-tap / Reset pill**, and **tap-to-inspect point HUD** on the native route map.
   - Tap **Download All 5 Report Files (`.zip`)** directly on the Trip Report card (or from Saved Trips / Export picker) — optionally rotating the device while OSM tiles download — and verify the saved `.zip` archive extracts cleanly with all 5 files (`.html`, `.pdf`, `.md`, `.csv`, `.gpx`).
   - Open the exported `.html` report in a browser (`file://`) and verify the embedded offline OpenStreetMap road background (or external mirror tiles + Off → On retry if exported without road maps) renders cleanly, and scrubbing the timeline slider never shifts page height (fixed-slot sample-and-hold HUD cards).
   - Tap **Add notes / tags…**, save tags (e.g. `commute, dpf-regen`) and notes, re-open the trip, and confirm tags/notes appear in the Trip Report card and exported PDF/HTML/Markdown.
   - Open **Trip trends & DPF** to verify cross-trip totals, fuel economy sparkline, DPF regen stats, and Markdown export; test **Vault ZIP backup → Export / Import `.zip`** to verify clean round-trip, manifest verification, and duplicate skipping.
3. **Offline editor & Backup Library check (no car needed)**:
   - Open **Backup library** or **Inspect / edit offline** and load a `.cuf` or `.kon` backup. Confirm tapping any setting card opens the option picker, highlights modified settings, filters via search + **Show modified settings only**, and blocks editing/restoring damaged or unsupported-part files.
   - Use **Compare with another backup…** on two same-bank backups; verify **Copy results** and **Save text report** export only the compared pair without leaking unrelated open editor captures.
   - Switch **Theme: Auto / Dark / Light** and rotate the device to confirm retained diagnostic cards and active editor state survive cleanly.
4. **Adapter Bench Test (ignition OFF OK)**:
   - Run **Adapter bench test** on your paired ELM327 adapter. Verify latency (`min`/`avg`/`max` ms), `22` local `AT` command checks (including `ATCFC1`, `ATFCSD30000A`, `ATCAF0`, `ATR0`, and final `ATD` reset confirmation), and **Local Diagnostics** / **Local ETACS Write** grades.
5. **Complete Vehicle Inspection Report & Multi-ECU Scan**:
   - Park with parking brake ON, ignition ON, engine OFF (`0 rpm`, `0 km/h`). Run **Inspection report** and verify all 4 steps (Mode `09` + IPT ratios, Multi-ECU Health Scan including silent/unscanned modules, Emissions Readiness & Freeze Frame, Engine Snapshot + supported PIDs), masked VIN, **Export report (PDF / HTML / Markdown)…**, and **Compare health scan with history…**. Also run standalone **Health scan** and verify **Export health report (PDF / HTML / Markdown)…**.
6. **Live 1.8L DI-DC Diesel Telemetry & Drive-Cycle Readiness Assistant**:
   - Run **Live sensors → 1.8L DI-DC Diesel & Turbo** with engine idling/warm; verify 2-column sensor cards, inline sparklines, `Min · Avg · Max` stats, threshold alert badges, post-stop summary card, and **Export live CSV log**.
   - Run **Drive-cycle assist** to confirm live Mode `01 01` monitor status badges, warm-ups/distance since clear, and clean `STOPPED` finalization when tapping Stop.
7. **Baseline ETACS read & fail-closed backups**:
   - With ignition ON, engine OFF, and battery `11.5–15.5 V`, run **Read ETACS Variant + Custom** and save both **Variant (`.kon`)** and **Custom (`.cuf`)** backups.
8. **Custom (`3B B2`) & Variant (`3B B0`) writes, Restore & DTC clear**:
   - Stage a single Custom change (e.g. `Auto fold mirror` → `Not Auto`), tap **Write Custom changes to car**, review the staged diff dialog, confirm `Auto-backup saved · Downloads/DiamondController/auto-….cuf` and read-back verification, and test the physical function.
   - Only write Variant changes after saving both `.kon` and `.cuf` backups; confirm live pre-write auto-backup, `11 01` ETACS reboot, post-reboot Variant read-back, and Custom `.cuf` restore prompt.
   - Verify **Restore backup (`.kon` / `.cuf`)** rejects corrupted CRC/copy files and auto-backs up live ECU state first. Use **Clear ETACS DTCs** (`14 FF 00`) or per-module Clear from Health Scan cards if any transient coding DTC appeared.

Keep vehicle reports, VINs, signing keys, and `.kon`/`.cuf` backups private and out of Git.
