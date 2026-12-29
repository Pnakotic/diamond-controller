# Diamond Controller

[![CI](https://github.com/Pnakotic/diamond-controller/actions/workflows/ci.yml/badge.svg)](https://github.com/Pnakotic/diamond-controller/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Pnakotic/diamond-controller?color=006857)](https://github.com/Pnakotic/diamond-controller/releases/latest)

**Diamond Controller** is a lightweight, zero-dependency Android diagnostic suite, **Continuous Live Trip Recorder (OBD-II + GPS)**, and **ETACS Variant & Custom coding editor** for Mitsubishi ASX / RVR / Outlander Sport vehicles using the `8637A640`–`8637A647` ETACS family. It communicates directly over a standard **Bluetooth Classic (SPP) ELM327** adapter — recording live multi-PID telemetry and GPS routes until ignition OFF, generating offline interactive HTML5/PDF/CSV/GPX trip reports and one-tap `.zip` bundles, tracking multi-trip fuel economy & DPF regeneration intervals, and editing ETACS coding with no Windows laptop, proprietary dongle, or third-party cloud service required.

Verified end-to-end on a 2012 EUR LHD 4WD 1.8L DI-DC 6MT Mitsubishi ASX (`8637A644` / `8637A644-B`, diagnostic version `19`), including full 172-field Variant & 40-field Custom decoding, CRC-16 `.kon`/`.cuf` backup export, and live Custom coding writes (`Auto fold mirror` → `Not Auto`).

---

## App Preview

### Dashboard (Light & Dark Mode — `v1.5.1`)
Compact, collapsible sections (*Diagnostics*, *ETACS Coding*, *Backups & Offline Tools*) with **Continuous Live Trip Recording (OBD + GPS)**, **4N13 Mode 21 Enhanced PIDs**, **ETACS & Body Live Data**, **Trip Vault**, **Multi-Trip Trends & DPF**, and native Light / Dark / Auto themes.

![Diamond Controller Dashboard — Light and Dark Themes](docs/images/app-dashboard.png)

### Live Trip Recorder, Interactive Route Heatmap & One-Tap `.zip` Bundle
Background foreground-service recording of all 32 supported OBD-II Mode `01` PIDs fused with phone GPS, real-time active DPF regeneration alerts (`≥ 550 °C`), smart 10-second ignition-OFF auto-stop (AS&G `0 RPM` safe), pinch-to-zoom & tap-to-inspect route heatmaps (offline vector or cached OSM tiles), searchable notes/tags, and **Download All 5 Report Files (`.zip`)** in one tap.

![Live Trip Recording and Completed Trip Report with Interactive GPS Route Heatmap](docs/images/app-trip-recorder.png)

### Interactive Offline HTML5 Trip Report (`.html`)
Self-contained offline HTML5 report with metric heatmap switching, optional embedded OpenStreetMap background, synchronized timeline scrubber with fixed-slot sample-and-hold HUD cards, and multi-channel telemetry graphs — zero external dependencies required.

![Interactive Offline HTML5 Trip Report](docs/images/trip-html-report.png)

### 4N13 Enhanced Mode `21` Live Watch & Multi-Trip DPF Trends
Strictly read-only Mitsubishi 4N13 Engine Mode `21` (`7E0 → 7E8`) probing & live byte/bit diff watch (`Δ B[i]: xx→yy`) alongside cross-trip fuel economy trends, DPF regeneration interval analytics, and portable Trip Vault `.zip` backups.

![4N13 Mode 21 Live Byte/Bit Watch and Multi-Trip DPF Analytics](docs/images/app-mode21-trends.png)

### Complete Vehicle Inspection Report & ELM327 Adapter Bench
One-tap 4-step stationary inspection with native **PDF (`.pdf`)**, offline **HTML5 (`.html`)**, **Markdown (`.md`)**, and plain-text export, Multi-ECU DTC hints, and a zero-bus-traffic ELM327 local capability & latency profiler.

![Vehicle Inspection Report and ELM327 Local Capability Profiler](docs/images/app-inspection-bench.png)

### 1.8L DI-DC Diesel & Turbo Live Dashboard & Drive-Cycle Readiness Assistant
Live sparklines, `Min · Avg · Max` stats, monotonic sample-rate tracking, active DPF/boost/coolant/voltage threshold alerts, and real-time `Incomplete → Ready` monitor guidance.

![1.8L DI-DC Diesel Live Telemetry and Emissions Drive-Cycle Readiness Assistant](docs/images/app-live-diesel.png)

### ETACS Custom (40) & Variant (172) Coding Editor
Searchable tap-to-edit setting cards, curated reversible presets, staged diff banners, `GEN2` hardware advisories, and fail-closed `.kon`/`.cuf` backup gates.

![ETACS Custom and Variant Coding Editor](docs/images/app-etacs-editor.png)

### Offline Browser Decoder & Comparator (`tools/compare.html`)
Drag-and-drop `.kon`, `.cuf`, Diamond Controller reports, or raw hex completely offline with CRC-16/X25 verification, copy-match checks, and 172-field Variant / 40-field Custom diffs.

![Offline Browser ETACS Decoder and Comparator](docs/images/offline-compare.png)

*(All previews use synthetic data and masked VINs — never real vehicle backups.)*

---

## Download & Requirements

Download the latest CI-built APK (< 500 KB, zero external dependencies) and SHA-256 checksum from **[Releases](https://github.com/Pnakotic/diamond-controller/releases/latest)**, or build from source in seconds with `./android/build.sh`.

- **Android**: Android 6.0+ (`minSdk 23`, `targetSdk 35`, zero-dependency native Java APK).
- **Adapter**: Paired **Bluetooth Classic (SPP)** ELM327 v1.5 adapter supporting ISO 15765-4 CAN 11-bit / 500 kbit/s (`ATTP6`). Use **Adapter bench test** inside the app to verify your adapter's local ISO-TP framing/flow-control commands before attempting ETACS writes. *(BLE-only adapters are not supported.)*
- **Vehicle state**: Parked safely, parking brake ON, **ignition ON**, **engine OFF** (`0 RPM`, `0 km/h`), and battery voltage between **11.5 V and 15.5 V**.

---

## Supported ETACS Modules

Diamond Controller verifies live module identification (`1A 87`) before reading or writing coding tables and strictly gates coding operations to the mapped family:

`8637A640` · `8637A641` · `8637A642` · `8637A643` · **`8637A644`** *(verified on-car)* · `8637A645` · `8637A646` · `8637A647` · `8637A914` · `8637A915` · `8637A920`

Unsupported ETACS part numbers can still be identified (`Identify ETACS`) and checked for OBD-II engine data, but coding reads and writes are refused rather than guessing byte offsets.

---

## Features

- **Full ETACS Read & Decode**: Opens extended KWP2000 session (`10 92`), reads module ID (`1A 87`), software (`1A 9C`), VIN (`1A 90`), duplicate **Variant** (`21 B0`, preserving the 4-byte trailer) and **Custom** (`21 B2`) payloads, and **ETACS DTCs** (`18 00 FF 00`).
- **Interactive Custom & Variant Editor + Coding Presets**:
  - Decodes all **40 Custom** settings and **172 Variant** settings into searchable, tap-to-edit cards.
  - Includes curated, reversible **Coding Presets / Recipes** (e.g. *Disable Auto-Fold Mirrors*, *Comfort Flasher + Welcome & Coming-Home Lights*, *Auto Door Lock by Speed*, *Quiet Lock/Unlock*, plus Variant unlock recipes) that safely skip options unavailable in Variant (`0x0F`) and stage changes for review before writing.
  - Filter by keyword (e.g. `mirror`, `wiper`, `drl`, `lock`) or toggle **Show modified settings only**.
  - Highlights `GEN2` hardware/module advisories inline before you stage a change.
- **Safe Custom (`3B B2`) & Variant (`3B B0`) Writes**:
  - Manual 8-byte ISO-TP multi-frame TX over ELM327 (with `ATCAF1` fallback on Custom and `7F xx 78` ResponsePending / `3E 02` handling).
  - Variant writes pause CAN DTC storage (`85 02`), unlock KWP2000 SecurityAccess (`27 01`/`27 02`), preserve the live 4-byte trailer, re-enable DTC storage with cleanup retry, verify ETACS reboot (`11 01`, tolerating `7F 11 78` ResponsePending) and post-reboot read-back, and prompt to restore your `.cuf` Custom backup afterward.
- **Standard `.kon` & `.cuf` Backups, Backup Library, Direct Diff, Cherry-Pick & Offline Mode**:
  - Exports and imports standard 1,233-byte UTF-8 BOM Mitsubishi `.kon` (Variant) and `.cuf` (Custom) files with CRC-16/X25 (`0x8408`) verification, interoperable with MMCodingWriter / MUT Coding Mitsubishi. Damaged, blank-part, or unsupported-part files are strictly inspection-only (offline editing, export, cherry-picking, and restore are blocked).
  - Built-in **Backup Library** automatically indexes saved and pre-write `.kon`/`.cuf` vehicle profiles (part number, masked VIN, timestamp, CRC status) for one-tap offline inspect, **direct Backup-to-Backup Diff** between any two `.kon` or `.cuf` files (with Copy/Save strictly bound to the compared pair without leaking unrelated open editor captures), diff against your current capture, or restore.
  - **Interactive Backup Diff & Selective Setting Cherry-Pick**: Diffs your active Custom or Variant buffer against any verified same-part backup in the library, lets you selectively stage individual settings via a checklist, and skips non-applicable (`0x0F` / unknown) values automatically.
- **Continuous Trip Recorder, Trip Vault & Analytics (`v1.4.0` – `v1.5.1`)**:
  - **Adaptive All-PID Continuous Recording**: Auto-discovers and logs all supported OBD-II Mode `01` PIDs (**32 standard PIDs** including Timing Advance, Fuel Level, Catalyst/DPF B1S2, Ambient Air Temp, Engine Oil Temp, and Engine Fuel Rate, plus derived **Boost (gauge)** with 255 kPa MAP ceiling disclosure) using a two-tier fast/slow polling loop fused with **phone GPS** (`LocationManager` unique fresh fixes, 3-fix teleport re-anchoring, route, speed, altitude, accuracy, and accurate moving/idle time accounting across intermittent OBD speed dropouts).
  - **Background Foreground Service, Watchdog & Smart Ignition-OFF Auto-Stop**: Runs inside `TripRecorderService` (`connectedDevice|location` with safe `connectedDevice`-only fallback, persistent notification with **Stop & Save** action). Automatically stops & saves after **10 seconds of sustained ECU silence** (`NO DATA` / `CAN ERROR` across `>= 3` cycles) — AS&G `0 RPM` safe, never misclassifying explicit ECU refusals (`7F 01 xx`) as ignition OFF, unblocking stalled adapters via an exchange watchdog, and preserving unsaved trips in memory with **Retry save**.
  - **Interactive Native Route Map, Notes/Tags, Multi-Trip Trends & Portable `.zip` Vault (`v1.5.0` – `v1.5.1`)**:
    - Atomically auto-saves every completed trip locally (`#DCTRIP-3`, backward-compatible with `#DCTRIP-1`/`#DCTRIP-2`, collision-safe filenames, integrity footer validation, VIN-masked, 12,000-sample compaction).
    - **Interactive GPS Route Heatmap (`TripMapView`)**: Pinch-to-zoom (`1x–8x`), drag panning, double-tap / Reset pill, **tap-to-inspect point HUD** (elapsed time, active metric, speed, altitude), opt-in RFC 9111 HTTP-compliant locally cached OpenStreetMap road map tiles (offline vector by default, `ETag`/`Last-Modified` `304` revalidation, `Cache-Control: no-store` & `Expires` enforcement, bounded disk pruning, immediate opt-out abort), date-line route unwrapping, proportional scale bar, and instant metric switcher.
    - **Trip Notes & Tags**: Attach searchable comma-separated tags (e.g. `commute, highway, dpf-regen`) and multi-line notes to any saved trip (atomic in-place rewrite) — automatically included in PDF, HTML5, and Markdown exports.
    - **Multi-Trip Trends & DPF Regen Analytics (`TripTrends`)**: Cross-trip totals, paired fuel economy trend sparkline (`L/100 km`), **DPF Regeneration Analytics** (detects regens `>= 550 °C`, average km between regens, km since last regen, peak DPF temp), alert breakdown, vehicle/tag filters, and Markdown export.
    - **Trip Vault Backup & Restore (`.zip`)**: Package all saved `.dctrip` trips into a portable `.zip` backup (reserving exact `manifest.txt` byte budget within the 64 MiB archive limit) and safely import archives with zip-slip path-traversal rejection, EOCD truncation detection, post-validation manifest verification, `tripId` deduplication, and `.damaged` local-copy quarantine recovery.
  - **5 Export Formats + One-Tap Compressed Bundle (`.zip`, `v1.5.1`)**:
    - **Interactive HTML5 (`.html`)** with optional **embedded offline OpenStreetMap background** (zero browser tile requests when OSM is enabled; falls back to non-referer-blocked external mirrors over `file://` with automatic tile retry on Off → On toggle, Web Mercator latitude clamping, and **fixed-slot sample-and-hold HUD cards** so timeline scrubbing never shifts page layout), **Vector PDF 1.4 (`.pdf`)** (with optional embedded OSM road map), **Markdown (`.md`)**, **Merged OBD + GPS CSV (`.csv`)**, and **Standard GPX 1.1 Track (`.gpx`)** with custom OBD extensions.
    - **Download All 5 Report Files (`.zip`)**: Packages all applicable trip report formats (`.html`, `.pdf`, `.md`, `.csv`, `.gpx` — or 4 without GPS) into one atomic, rotation-safe compressed archive from the Trip Report banner, export picker, or Saved Trips menu.
- **4N13 Enhanced Mode `21` & ETACS / Body Live Data (`v1.5.0` – `v1.5.1`, strictly read-only)**:
  - **Mitsubishi 4N13 Enhanced Mode `21` (`EnhancedEngineScan`)**: Read-only `21 xx` probing on physical Engine CAN `7E0 → 7E8` across curated 4N13 DPF/Exhaust, Boost/EGR, Injector/Rail, and Switch/Relay groups, optional full `21 00`–`21 FF` discovery sweep, and **Live Byte/Bit Watch** with atomic per-cycle staging, cooperative Stop vs transport-error status reporting, and real-time byte/bit diff highlighting (`B[i]: xx→yy (b3:0→1)`) plus VIN-masked `.txt` capture export.
  - **ETACS Live Data List & Companion Body Modules (`EtacsLiveData`)**: Read-only KWP2000 `10 92` → `21 xx` → `10 81` ETACS (`620 → 504`) live switch/input monitor (excluding coding tables `21 B0`/`21 B2` from live watch) with compact real-time bit-toggle detection, plus one-tap read-only snapshot across **Combination Meter (`6A0 → 514`)**, **A/C ECU (`688 → 511`)**, **TPMS (`600 → 500`)**, and **ABS/ASC (`784 → 785`)**.
- **Deeper Diagnostics & Workshop Suite (`v1.2.0` – `v1.3.1`)**:
  - **One-Tap Complete Vehicle Inspection Report (PDF, HTML, Markdown & Text)**: Runs a 4-step read-only stationary pass (Engine Snapshot → Emissions Readiness & Freeze Frame → Mode `09` ECU Info → Multi-ECU Health Scan) with post-snapshot and pre-scan stationary rechecks, honest 4-step coverage tracking (excluding `"Unavailable"`/`"No data"` placeholders from measured sensor counts), and **100%-complete export** in native vector **PDF (`.pdf`)**, offline print-ready **HTML5 (`.html`)**, **Markdown (`.md`)**, and **Plain Text (`.txt`)** — including adapter & voltage info, masked VIN, Mode `09` ECU address, InfoTypes, CALIDs, CVNs, and full per-monitor IPT ratios, all responding/unscanned/silent CAN modules with `tx → rx` IDs, Mode `03`/`07`/`0A` coverage, `[coding]` badges & DTC hints, Readiness ignition type/MIL/DTC count/monitor types, independent Mode `02` Freeze Frame readings, grouped Engine Sensors with active threshold alerts, and advertised Mode `01` PID list.
  - **Multi-ECU Health Scan (read-only) + PDF / HTML / Markdown Export**: Stationary scan across Engine OBD-II (`7E0 → 7E8`) plus up to 10 verified Mitsubishi ASX / GS-platform CAN modules (ETACS, Combination Meter, ABS/ASC, 4WD/AWC, KOS/WCM/Immo, EPS, OSS, AS&G, SAS, Transmission) with fast probing (`ATST32`), part-number read (`1A 87` / `22 F1 87`), KWP2000 `18 00 FF 00` + UDS `19 02 FF` fallback, guaranteed session close (`10 81` / `10 01`), and standalone **PDF / HTML / Markdown** health report export.
  - **Per-Module Trouble Code Clear (stationary & voltage-gated)**: Clears DTCs on individual faulted modules directly from Health Scan cards — using physical Engine OBD-II addressing (`ATSH7E0`/`ATCRA7E8`, Mode `04`, never broadcast to TCM) or module-specific UDS (`14 FF FF FF`) / KWP2000 (`14 FF 00`) with immediate read-back verification, explicit coverage reporting, and automatic abort if session open returns unresolved `7F 10 78` or mismatched `50 xx`.
  - **ELM327 Capability & Latency Profiler (Adapter Bench Test)**: Sends only local `AT` commands (0 CAN/OBD bus frames) sharing the exact mandatory setup definitions (`VehicleCheck.SETUP`, `Etacs.SETUP` including `ATCFC1` and `ATFCSD30000A`) and `Probe` identity validation to measure min/avg/max latency, grade local **Diagnostics** vs **ETACS Writing** support, stop immediately on incomplete serial prompts, and verify final `ATD` reset confirmation.
  - **Emissions Drive-Cycle & Readiness Assistant**: Live Mode `01 01` monitor tracker paired with warm-ups & distance since DTC clear (`01 30`/`01 31`), coolant, speed, and RPM — tracks `Incomplete → Ready` transitions live, reflects the latest monitor state accurately even if a monitor regresses, shares one inspection-eligibility predicate (handling 0 supported monitors and MIL ON), clears unavailable live readings, finalizes `STOPPED` with preserved error/timeout reasons on every exit, and provides Mitsubishi/EOBD drive-cycle tips.
  - **Expanded Offline Mitsubishi & OBD-II DTC Dictionary + Probable-Cause Hints**: Built-in `DtcCatalog` translates ETACS (`B1xxx`/`B2xxx`), CAN (`U0xxx`/`U1xxx`), chassis/ABS/4WD/EPS (`C1xxx`/`C2xxx`), CVT, and OBD-II / 1.8L DI-DC diesel (`P0xxx`/`P1xxx`/`P2xxx`) codes into plain English with workshop probable-cause hints, highlights `[coding]`-related faults (`B222C`, `U1415`–`U1419`), and falls back to SAE J2012 subsystem decoding for unlisted codes.
  - **OBD-II Mode `03` / `07` / `0A`, Readiness & Freeze Frame**: Reads Stored, Pending, and Permanent codes plus a full Mode `01 01` diesel/petrol emissions readiness breakdown (PM Filter/DPF, Boost, EGR, Exhaust Gas Sensor, etc.) and Mode `02` freeze-frame sensor snapshot.
  - **Mode `09` ECU Info (read-only)**: Physically addresses Engine ECU (`7E0 → 7E8`) to read masked VIN (`09 02`), Calibration IDs (`09 04`), Calibration Verification Numbers (`09 06`), and Diesel/Spark In-Use Performance Tracking (`09 0B` / `09 08`) with strict payload validation.
  - **Battery, Cranking & Alternator Health Test**: High-rate (~4 Hz) voltage & RPM monitor that grades resting battery voltage, starter cranking voltage dip, and alternator charging output with a live voltage sparkline and automatic finalization on Stop or timeout.
  - **1.8L DI-DC Diesel & Turbo Live Dashboard, Threshold Alerts & Min/Avg/Max CSV Logger**: Displays live readings and 32-PID snapshots in a 2-column sensor card grid with **Core (4 PIDs · fast)**, **1.8L DI-DC Diesel & Turbo (11 PIDs — Boost, Fuel Rail, EGR + Error, Cat/DPF)**, **Extended Engine / Diesel**, and a persisted **Custom PID Watchlist**, inline sparklines, automatic **Threshold Alerts** (low/overcharging battery, overheating coolant, overboost, EGR error, DPF regen temp), monotonic whole-session **Min / Avg / Max + sample rate (Hz)** tracking (accurate even beyond the 5,000-row CSV buffer cap), one-tap **CSV export**, and a **Show raw log** toggle.
  - **Local Diagnostic History & Scan-to-Scan Comparison**: Automatically stores completed Health Scans, Inspections, and Readiness snapshots locally with masked VINs and a non-reversible SHA-256 vehicle fingerprint (never persisting raw VINs), and diffs scans into New, Recurring, and Resolved faults — surfacing per-module and per-mode coverage gaps and using neutral wording whenever vehicle identity is distinct, legacy part-only, missing, or conflicting.
- **Dashboard Layout & Dark Mode**: Organizes actions into compact, collapsible sections (*Diagnostics*, *ETACS Coding*, *Backups & Offline Tools*) with a built-in **Auto / Dark / Light** theme switcher (protected against mid-session ambient night-mode restarts) and remembers your last-used Bluetooth adapter automatically.

---

## Built-In Safety Gates

Every write, clear, and stationary diagnostic path is guarded by multiple independent checks (verified by virtual-adapter JVM tests):

| Safeguard | How it protects your vehicle |
| --- | --- |
| **Stationary & voltage gate** | Blocks all ETACS writes, per-module DTC clears, and Inspection scans if engine `RPM != 0`, speed `!= 0`, ECU `7E8` missing, or battery `< 11.5 V` / `> 15.5 V`; Inspection also aborts on contradictory snapshot motion and rechecks `01 0C`/`01 0D` immediately before opening CAN module sessions. |
| **Fail-closed pre-write backups** | Requires exporting an **unedited original** `.cuf` before Custom writes and **both original `.kon` and `.cuf`** before Variant writes; automatically reads and saves the connected ECU's live coding (both live Variant **and** live Custom before Variant writes) to **`Downloads/DiamondController/`** (Android 10+; `Android/data/.../files/backups/` on Android 6–9) and **aborts before writing** if backup storage fails. |
| **Strict identity & baseline drift check** | Requires a verified, supported part number (never wildcards or fabricates a default part), restricts cherry-picking to matching supported parts, re-reads `1A 87` and `21 B2`/`21 B0` immediately before writing, and aborts staged edits if live ECU bytes drifted since your reviewed read. |
| **Validated framing, prompt sync & physical addressing** | Disables adapter echo (`ATE0`), strips echoed frames, supports general `ATD1` DLC `1..8` and headerless Mode `21` replies while filtering mismatched CAN headers, stops immediately on incomplete serial prompts, uses physical Engine addressing (`ATSH7E0`/`ATCRA7E8`) for Mode `04` clears, aborts module clears on unresolved `7F 10 78` or mismatched `50 xx`, and suppresses both fallback retries and `10 81` session close if `ATCAF1`/`ATR1` recovery fails. |
| **Trailer preservation** | Slices and re-attaches the live 4-byte ETACS trailer untouched on every Variant (`3B B0`) write. |
| **Staged diff confirmation & offline guard** | Displays every modified setting (`Old → New`), raw byte changes, CRC-16, and `GEN2` warnings before transmitting; damaged or unknown-part files remain strictly inspection-only (including across text-report round-trips), standalone backup comparisons never leak unrelated editor captures, and offline files cannot bypass live baseline / backup gates. |
| **Background-safe writes & cancel guard** | Decouples active writes, DTC clears, and async Trip exports (PDF / HTML / Bundle ZIP) from Activity backgrounding/rotation, protects actively streaming ZIPs from cleanup, confirms before force-cancelling a write, prevents stale dialog clicks from cancelling an active session, and redacts `27 02` SecurityAccess keys and full VINs from persisted files and exports. |
| **Verified DTC re-enable & reboot** | Skips `85 02` on unconfirmed CAN routes, checks explicit CAN bus errors on DTC storage re-enable, retries failed re-enable on the cleanup channel, refuses to send `11 01` or `10 81` if ETACS routing cannot be re-confirmed, and distinguishes definitive `11 01` reboot rejection (`7F 11 xx`) from `7F 11 78` ResponsePending before reconnecting and verifying read-back. |
| **Honest read-back & coverage reporting** | Marks writes, DTC clears, and inspections complete only when live read-back confirms all required steps (flagging lost/pending confirmation with mutated live read-back as `uncertain`, distinguishing cooperative Stop from transport failures in live watches, and reporting partial/unavailable OBD modes honestly), never substitutes staged bytes as live state, and preserves pending edits in the other coding bank. |

---

## Safe Field Workflow

1. **Bench-test your adapter (optional, no ignition needed)**: Run **Adapter bench test** once on any new ELM327 adapter to verify local `AT` framing/flow-control commands (`ATCFC1`, `ATFCSD30000A`, `ATCAF0`, `ATR0`) and latency before touching ETACS.
2. **Read & back up**: Park safely (parking brake ON, ignition ON, engine OFF), run **Read ETACS Variant + Custom**, and save both **Variant (`.kon`)** and **Custom (`.cuf`)** backups. Keep backups, VINs, and logs private and out of Git.
3. **Start with a Custom change**: Open the **Custom** tab, edit a setting (for example, `Auto fold mirror` at `B3 &0xF0` from `OPN/CLS Keyless` → `Not Auto` to stop automatic lock/unlock folding while keeping the cabin switch active), tap **Write Custom changes to car**, confirm the diff, and wait for read-back verification.
4. **Variant changes**: Confirm both `.kon` and `.cuf` backups are saved first, review any `GEN2` hardware warnings, expect ETACS to reboot (`11 01`), and use the post-reboot prompt to restore your `.cuf` Custom backup if ETACS reset Custom settings.
5. **Verify**: Run **Inspection report** or **Scan all ECUs** (clearing transient coding DTCs via **Clear ETACS DTCs** or per-module Clear if needed), compare against your previous scan in **Diagnostic history**, and test the physical vehicle function.

---

## Repository Layout & Building from Source

```text
android/      Zero-dependency Java 8 Android app (src/, res/, test/, build.sh, test.sh)
docs/         Technical ETACS & diagnostic protocol reference, field notes, and README images (docs/images/)
tools/        Offline browser .kon/.cuf/report/raw-hex decoder + comparator (compare.html, etacs.js, etacs.test.cjs)
.github/      GitHub Actions CI and automated Release APK workflows
```

### Build & test locally (Linux)

Requires **JDK 17 or 21**, **`zip`**, **Node.js**, and **Android SDK Platform 35 + Build Tools 35.0.0** (`ANDROID_HOME` set).

```sh
# Run pure-JVM unit & virtual-adapter tests (no hardware or Android SDK needed)
./android/test.sh

# Run JVM tests, compile, dex, align, sign, and verify android/Diamond-Controller.apk
./android/build.sh

# Run offline browser decoder/comparator tests
node tools/etacs.test.cjs
```

See [`android/README.md`](android/README.md) for signing-key (`ASX_TEST_KEY`), API-23 DEX verification, and on-device testing details.

---

## Documentation & References

- **[ETACS & Diagnostics Technical Reference](docs/etacs.md)** — supported hardware, complete 40-field Custom table, 172-field Variant overview, CAN/KWP2000/ISO-TP/OBD-II wire protocol, Mode `09` & Adapter Bench AT matrix, NRC codes, `.kon`/`.cuf` byte layout, and recovery checklist.
- **[Android Build & Device Guide](android/README.md)** — build instructions, test suite coverage (Sections 1–37), API-23 DEX verification, and `v1.5.1` on-device verification checklist.
- **[Offline Browser Decoder & Comparator](tools/compare.html)** — open locally alongside [`tools/etacs.js`](tools/etacs.js) to drag-and-drop `.kon` (172 Variant fields), `.cuf` (40 Custom fields), Diamond Controller text reports, or raw hex with offline CRC-16/X25 verification, copy-match checks, missing/unsupported ETACS part warnings, and side-by-side diffs.
- **2012 Mitsubishi ASX Workshop Manual (JDMFSM)**:
  - [ETACS customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM)
  - [M.U.T.-III data list](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM) & [ETACS diagnostic codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)
  - [Mirror settings](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) & [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM)

---

## License & Disclaimer

Licensed under [`Apache-2.0-NC`](LICENSE-APACHE-2.0-NC) **and** [`MITNC-1.1`](LICENSE-MITNC-1.1) (`SPDX-License-Identifier: LicenseRef-Apache-2.0-NC AND LicenseRef-MITNC-1.1`; see [`LICENSE`](LICENSE)).

This project was largely **AI-assisted / vibe-coded** and validated with automated JVM tests and on-vehicle testing on a 2012 Mitsubishi ASX (`8637A644-B`). Diamond Controller is unaffiliated with Mitsubishi Motors and is provided **as-is, without warranty of any kind**. Writing configuration bytes to vehicle ECUs carries risk; inspect the code, always keep verified `.kon` and `.cuf` backups, and use at your own risk.

Mitsubishi, ASX, RVR, Outlander, ETACS, and M.U.T.-III are trademarks of Mitsubishi Motors Corporation. ELM327 is a trademark of Elm Electronics. All other trademarks belong to their respective owners.
