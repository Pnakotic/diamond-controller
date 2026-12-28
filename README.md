# Diamond Controller

[![CI](https://github.com/Pnakotic/diamond-controller/actions/workflows/ci.yml/badge.svg)](https://github.com/Pnakotic/diamond-controller/actions/workflows/ci.yml)

**Diamond Controller** is a lightweight, zero-dependency Android diagnostic and **ETACS Variant & Custom coding editor** for Mitsubishi ASX / RVR / Outlander Sport vehicles using the `8637A640`–`8637A647` ETACS family. It communicates directly over a standard **Bluetooth Classic (SPP) ELM327** adapter — no Windows laptop, proprietary dongle, or third-party cloud service required.

Verified end-to-end on a 2012 EUR LHD 4WD 1.8L DI-DC 6MT Mitsubishi ASX (`8637A644` / `8637A644-B`, diagnostic version `19`), including full 172-field Variant & 40-field Custom decoding, CRC-16 `.kon`/`.cuf` backup export, and live Custom coding writes (`Auto fold mirror` → `Not Auto`).

---

## Download & Requirements

Download the latest CI-built APK and SHA-256 checksum from **[Releases (`v1.2.0`)](https://github.com/Pnakotic/diamond-controller/releases/latest)**, or build from source in seconds with `./android/build.sh`.

- **Android**: Android 6.0+ (`minSdk 23`, `targetSdk 35`, lightweight zero-dependency native Java APK).
- **Adapter**: Paired **Bluetooth Classic (SPP)** ELM327 v1.5 adapter supporting ISO 15765-4 CAN 11-bit / 500 kbit/s (`ATTP6`). *(BLE-only adapters are not supported.)*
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
  - Variant writes pause CAN DTC storage (`85 02`), unlock KWP2000 SecurityAccess (`27 01`/`27 02`), preserve the live 4-byte trailer, re-enable DTC storage with cleanup retry, verify ETACS reboot (`11 01`) and post-reboot read-back, and prompt to restore your `.cuf` Custom backup afterward.
- **Standard `.kon` & `.cuf` Backups, Backup Library, Direct Diff, Cherry-Pick & Offline Mode**:
  - Exports and imports standard 1,233-byte UTF-8 BOM Mitsubishi `.kon` (Variant) and `.cuf` (Custom) files with CRC-16/X25 (`0x8408`) verification, interoperable with MMCodingWriter / MUT Coding Mitsubishi. Damaged, blank-part, or unsupported-part files are strictly inspection-only (offline editing, export, cherry-picking, and restore are blocked).
  - Built-in **Backup Library** automatically indexes saved and pre-write `.kon`/`.cuf` vehicle profiles (part number, masked VIN, timestamp, CRC status) for one-tap offline inspect, **direct Backup-to-Backup Diff** between any two `.kon` or `.cuf` files, diff against your current capture, or restore.
  - **Interactive Backup Diff & Selective Setting Cherry-Pick**: Diffs your active Custom or Variant buffer against any verified same-part backup in the library, lets you selectively stage individual settings via a checklist, and skips non-applicable (`0x0F` / unknown) values automatically.
- **Deeper Diagnostics & Workshop Suite (`v1.2.0` – `v1.3.0`)**:
  - **One-Tap Complete Vehicle Inspection Report (HTML + Text)**: Runs a 4-step read-only stationary pass (Engine Snapshot → Emissions Readiness & Freeze Frame → Mode `09` ECU Info → Multi-ECU Health Scan) and exports a self-contained, offline, print-ready **HTML workshop report** (masked VIN, ECU inventory, DTC hints, readiness table, and sensor grid) alongside a plain-text report.
  - **Multi-ECU Health Scan (read-only)**: Stationary scan across Engine OBD-II (`7E0 → 7E8`) plus up to 10 verified Mitsubishi ASX / GS-platform CAN modules (ETACS, Combination Meter, ABS/ASC, 4WD/AWC, KOS/WCM/Immo, EPS, OSS, AS&G, SAS, Transmission) with fast probing (`ATST32`), part-number read (`1A 87` / `22 F1 87`), KWP2000 `18 00 FF 00` + UDS `19 02 FF` fallback, and guaranteed session close (`10 81` / `10 01`).
  - **Per-Module Trouble Code Clear (stationary & voltage-gated)**: Clears DTCs on individual faulted modules directly from Health Scan cards — using physical Engine OBD-II addressing (`ATSH7E0`/`ATCRA7E8`, Mode `04`, never broadcast to TCM) or module-specific UDS (`14 FF FF FF`) / KWP2000 (`14 FF 00`) with immediate read-back verification and explicit coverage reporting.
  - **ELM327 Capability & Latency Profiler (Adapter Bench Test)**: Sends only local AT commands (0 CAN bus frames) to measure ms/query latency and test required ISO-TP framing/flow-control commands (`ATAL`, `ATST`, `ATSH`, `ATCRA`, `ATCAF0/1`, `ATR0/1`, `ATFC*`), grading any adapter for **Diagnostics** vs **Safe ETACS Writing** before you attempt a write.
  - **Emissions Drive-Cycle & Readiness Assistant**: Live Mode `01 01` monitor tracker paired with warm-ups & distance since DTC clear (`01 30`/`01 31`), coolant, speed, and RPM — highlights `Incomplete → Ready` transitions live and gives Mitsubishi/EOBD drive-cycle tips for remaining incomplete monitors.
  - **Expanded Offline Mitsubishi & OBD-II DTC Dictionary + Probable-Cause Hints**: Built-in `DtcCatalog` translates ETACS (`B1xxx`/`B2xxx`), CAN (`U0xxx`/`U1xxx`), chassis/ABS/4WD/EPS (`C1xxx`/`C2xxx`), CVT, and OBD-II / 1.8L DI-DC diesel (`P0xxx`/`P1xxx`/`P2xxx`) codes into plain English with workshop probable-cause hints, highlights `[coding]`-related faults (`B222C`, `U1415`–`U1419`), and falls back to SAE J2012 subsystem decoding for unlisted codes.
  - **OBD-II Mode `03` / `07` / `0A`, Readiness & Freeze Frame**: Reads Stored, Pending, and Permanent codes plus a full Mode `01 01` diesel/petrol emissions readiness breakdown (PM Filter/DPF, Boost, EGR, Exhaust Gas Sensor, etc.) and Mode `02` freeze-frame sensor snapshot.
  - **Mode `09` ECU Info (read-only)**: Physically addresses Engine ECU (`7E0 → 7E8`) to read masked VIN (`09 02`), Calibration IDs (`09 04`), Calibration Verification Numbers (`09 06`), and Diesel/Spark In-Use Performance Tracking (`09 0B` / `09 08`) with strict payload validation.
  - **Battery, Cranking & Alternator Health Test**: High-rate (~4 Hz) voltage & RPM monitor that grades resting battery voltage, starter cranking voltage dip, and alternator charging output with a live voltage sparkline and automatic finalization on Stop or timeout.
  - **1.8L DI-DC Diesel & Turbo Live Dashboard, Threshold Alerts & Min/Avg/Max CSV Logger**: Displays live readings and 26-PID snapshots in a 2-column sensor card grid with **Core (4 PIDs · fast)**, **1.8L DI-DC Diesel & Turbo (11 PIDs — Boost, Fuel Rail, EGR + Error, Cat/DPF)**, **Extended Engine / Diesel**, and a persisted **Custom PID Watchlist**, inline sparklines, automatic **Threshold Alerts** (low/overcharging battery, overheating coolant, overboost, EGR error, DPF regen temp), full **Min / Avg / Max + sample rate (Hz)** session summaries, one-tap **CSV export**, and a **Show raw log** toggle.
  - **Local Diagnostic History & Scan-to-Scan Comparison**: Automatically stores completed Health Scans and Readiness snapshots locally (grouped by masked vehicle profile with custom vehicle nicknames) and diffs scans into New, Recurring, and Resolved faults — surfacing per-module and per-mode coverage gaps and using neutral cross-vehicle wording when comparing different profiles.
- **Dashboard Layout & Dark Mode**: Organizes actions into compact, collapsible sections (*Diagnostics*, *ETACS Coding*, *Backups & Offline Tools*) with a built-in **Auto / Dark / Light** theme switcher (protected against mid-session ambient night-mode restarts) and remembers your last-used Bluetooth adapter automatically.

---

## Built-In Safety Gates

Every write and clear path is guarded by multiple independent checks (verified by virtual-adapter JVM tests):

| Safeguard | How it protects your vehicle |
| --- | --- |
| **Stationary & voltage gate** | Blocks all ETACS writes and per-module DTC clears if engine `RPM != 0`, speed `!= 0`, ECU `7E8` missing, or battery `< 11.5 V` / `> 15.5 V`; preflight refusals leave your reviewed session baseline and staged edits intact. |
| **Fail-closed pre-write backups** | Requires exporting an **unedited original** `.cuf` before Custom writes and **both original `.kon` and `.cuf`** before Variant writes; automatically reads and saves the connected ECU's live coding (both live Variant **and** live Custom before Variant writes) to **`Downloads/DiamondController/`** (Android 10+; `Android/data/.../files/backups/` on Android 6–9) and **aborts before writing** if backup storage fails. |
| **Strict identity & baseline drift check** | Requires a verified, supported part number (never wildcards or fabricates a default part), restricts cherry-picking to matching supported parts, re-reads `1A 87` and `21 B2`/`21 B0` immediately before writing, and aborts staged edits if live ECU bytes drifted since your reviewed read. |
| **Validated framing & physical addressing** | Disables adapter echo (`ATE0`), strips echoed frames, filters mismatched CAN headers during ISO-TP assembly, verifies `OK` on `ATCAF0`/`ATR0`/`ATSH*`/`ATCRA*` before transmitting, uses physical Engine addressing (`ATSH7E0`/`ATCRA7E8`) for Mode `04` clears so TCM is never broadcast-cleared, and refuses fallback retries if `ATCAF1`/`ATR1` recovery fails. |
| **Trailer preservation** | Slices and re-attaches the live 4-byte ETACS trailer untouched on every Variant (`3B B0`) write. |
| **Staged diff confirmation & offline guard** | Displays every modified setting (`Old → New`), raw byte changes, CRC-16, and `GEN2` warnings before transmitting; damaged or unknown-part files remain strictly inspection-only (including across text-report round-trips) and offline files cannot bypass live baseline / backup gates. |
| **Background-safe writes & cancel guard** | Decouples active writes and DTC clears from Activity backgrounding/rotation, confirms before force-cancelling a write, prevents stale dialog clicks from cancelling an active session, and redacts `27 02` SecurityAccess keys from error reports. |
| **Verified DTC re-enable & reboot** | Skips `85 02` on unconfirmed CAN routes, checks explicit CAN bus errors on DTC storage re-enable, retries failed re-enable on the cleanup channel, refuses to send `11 01` or `10 81` if ETACS routing cannot be re-confirmed, and checks explicit `11 01` reboot rejection (`7F 11 xx`) and reconnect before claiming reboot. |
| **Honest read-back verification** | Marks writes and DTC clears successful only when live read-back confirms the target state (reporting partial/unavailable OBD modes and non-active DTC states honestly), never substitutes staged bytes as live state, invalidates uncertain baselines, and preserves pending edits in the other coding bank. |

---

## Safe Field Workflow

1. **Read & back up**: Park safely (parking brake ON, ignition ON, engine OFF), run **Read ETACS Variant + Custom**, and save both **Variant (`.kon`)** and **Custom (`.cuf`)** backups. Keep backups, VINs, and logs private and out of Git.
2. **Start with a Custom change**: Open the **Custom** tab, edit a setting (for example, `Auto fold mirror` at `B3 &0xF0` from `OPN/CLS Keyless` → `Not Auto` to stop automatic lock/unlock folding while keeping the cabin switch active), tap **Write Custom changes to car**, confirm the diff, and wait for read-back verification.
3. **Variant changes**: Confirm both `.kon` and `.cuf` backups are saved first, review any `GEN2` hardware warnings, expect ETACS to reboot (`11 01`), and use the post-reboot prompt to restore your `.cuf` Custom backup if ETACS reset Custom settings.
4. **Verify**: Run **Scan all ECUs** (or check ETACS DTCs, clearing transient coding DTCs via **Clear ETACS DTCs** or per-module Clear if needed), compare against your previous scan in **Diagnostic history**, and test the physical vehicle function.

---

## Repository Layout & Building from Source

```text
android/   Zero-dependency Java 8 Android app (src/, res/, test/, build.sh, test.sh)
docs/      Technical ETACS protocol, field tables, .kon/.cuf format, and field notes
tools/     Offline browser .kon/.cuf & Variant/Custom decoder + comparator (compare.html, etacs.js)
.github/   GitHub Actions CI and automated Release APK workflows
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

See [`android/README.md`](android/README.md) for signing-key (`ASX_TEST_KEY`) and device testing details.

---

## Documentation & References

- **[ETACS Technical Reference & Field Notes](docs/etacs.md)** — supported hardware, complete 40-field Custom table, Variant overview, CAN/KWP2000/ISO-TP wire protocol, NRC codes, `.kon`/`.cuf` byte layout, and recovery checklist.
- **[Android Build & Device Guide](android/README.md)** — build instructions and on-device verification checklist.
- **[Offline Browser Decoder & Comparator](tools/compare.html)** — open locally alongside [`tools/etacs.js`](tools/etacs.js) to drag-and-drop `.kon` (172 Variant fields), `.cuf` (40 Custom fields), or Diamond Controller text reports with offline CRC-16/X25 verification and side-by-side diffs.
- **2012 Mitsubishi ASX Workshop Manual (JDMFSM)**:
  - [ETACS customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM)
  - [M.U.T.-III data list](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM) & [ETACS diagnostic codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)
  - [Mirror settings](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) & [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM)

---

## License & Disclaimer

Licensed under [`Apache-2.0-NC`](LICENSE-APACHE-2.0-NC) **and** [`MITNC-1.1`](LICENSE-MITNC-1.1) (`SPDX-License-Identifier: LicenseRef-Apache-2.0-NC AND LicenseRef-MITNC-1.1`; see [`LICENSE`](LICENSE)).

This project was largely **AI-assisted / vibe-coded** and validated with automated JVM tests and on-vehicle testing on a 2012 Mitsubishi ASX (`8637A644-B`). Diamond Controller is unaffiliated with Mitsubishi Motors and is provided **as-is, without warranty of any kind**. Writing configuration bytes to vehicle ECUs carries risk; inspect the code, always keep verified `.kon` and `.cuf` backups, and use at your own risk.

Mitsubishi, ASX, RVR, Outlander, ETACS, and M.U.T.-III are trademarks of Mitsubishi Motors Corporation. ELM327 is a trademark of Elm Electronics. All other trademarks belong to their respective owners.
