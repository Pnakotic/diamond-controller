# Mitsubishi ASX ETACS Technical Reference & Field Notes

This document summarizes the verified CAN / KWP2000 diagnostic protocol, coding layouts, `.kon`/`.cuf` backup format, field tables, and on-vehicle observations for Mitsubishi ETACS modules in the **`8637A640`–`8637A647`** family (verified end-to-end on a 2012 EUR LHD 4WD 1.8L DI-DC 6MT Mitsubishi ASX with module `8637A644`, software `8637A644-B`, diagnostic version `19`).

---

## 1. Supported ETACS Hardware Family

Diamond Controller gates all coding reads and writes to the following explicitly mapped ETACS part numbers (`EtacsCatalog.supportsPart`):

`8637A640`, `8637A641`, `8637A642`, `8637A643`, `8637A644`, `8637A645`, `8637A646`, `8637A647`, `8637A914`, `8637A915`, `8637A920`

- **Why strict part gating matters**: Earlier Lancer X / Outlander XL units (e.g. `8637A212`–`8637A322`, `8637A651`–`8637A657`) and later Outlander III / late ASX units (`8637B...`) use different Variant bit layouts, payload lengths, and/or SecurityAccess key parameters. Diamond Controller verifies live `1A 87` identification before reading or writing coding tables and refuses unsupported part numbers rather than guessing offsets.
- **On-vehicle baseline (`8637A644-B`, diag version `19`)**:
  - **Variant (`21 B0` → `61 B0`)**: `54` payload bytes = **`50` Variant data bytes + `4`-byte trailer**.
  - **Custom (`21 B2` → `61 B2`)**: **`25` Custom data bytes** (no trailer).

---

## 2. Verified Auto Fold Mirror Mapping

On 27 December 2026, Diamond Controller `1.0.0` executed a live Custom coding write (`3B B2`) on the 2012 ASX (`8637A644-B`), changing **Auto fold mirror** (`B3 &0xF0`) from `0x3` (`OPN/CLS Keyless`) to `0x0` (`Not Auto`), verified immediately via `21 B2` read-back and physical lock/unlock + cabin switch testing.

| Custom `B3 &0xF0` value | Workshop manual label | Verified behaviour |
| --- | --- | --- |
| `0` (`0x0`) | Not Auto | No automatic fold/unfold on lock/unlock; cabin mirror switch works normally (**verified on 2012 ASX**). |
| `1` (`0x1`) | Open Vehicle SPD | Unfold mirrors when reaching threshold speed. |
| `2` (`0x2`) | Open/Close by IG | Fold/unfold synchronized with ignition state. |
| `3` (`0x3`) | OPN/CLS Keyless | Fold/unfold on keyless/remote lock and unlock (**factory baseline observed on 2012 ASX**). |
| `15` (`0xF`) | Cannot select | Unavailable for the vehicle's current Variant/equipment configuration. |

### Custom vs. Variant mirror interaction

- **Custom `Auto fold mirror` (`B3 &0xF0`)**: Controls automatic lock/unlock folding. Changing this single nibble via Custom `3B B2` requires **no SecurityAccess** and **no ETACS reboot**.
- **Custom `Multi mode` (`B12 &0xF0`)**: Separately controls double-press remote mirror fold/unfold (`0x4 = D/M:O&C`, `0x0 = Disable`).
- **Variant `Fold mirror` (`B22 &0x20 = 1`, `Enable`)** and **Variant `Auto fold mirror` (`B19 &0x04 = 1`, `Keyless/KOS`)**: Keep these enabled so the electric mirror folding hardware and cabin switch remain active.

---

## 3. Complete Custom Coding Table (`21 B2` / `3B B2`)

Custom coding is nibble-packed across zero-based bytes `0..22` (total payload `25` bytes on `8637A644-B`). Each field occupies either the low nibble (`mask = 0x0F`, bits `0..3`) or high nibble (`mask = 0xF0`, bits `4..7`, shifted right by 4). On every field, nibble value **`15` (`0xF`)** means **`Cannot select`** (not enabled/equipped in Variant coding).

| Byte (0-based / 1-based) | Mask | Field | Option codes (`15` = `Cannot select`) |
| --- | --- | --- | --- |
| `0` (Android `1`) | `0x0F` | Turn power source | `0`=ACC or IG1, `1`=IG1 |
| `0` (Android `1`) | `0xF0` | Comfort flasher | `0`=Disable, `1`=Enable |
| `1` (Android `2`) | `0x0F` | Hazard answer back | `0`=Lock:1, Unlock:2, `1`=Lock:1, Unlock:0, `2`=Lock:0, Unlock:2, `3`=Lock:2, Unlock:1, `4`=Lock:0, Unlock:1, `5`=Lock:2, Unlock:0, `6`=Lock:0, Unlock:0 |
| `1` (Android `2`) | `0xF0` | Front wiper operation | `0`=Normal INT, `1`=Variable INT, `2`=Speed Sensitive, `3`=Rain Sensitive |
| `2` (Android `3`) | `0x0F` | Front/rear wiper washer | `0`=Only Washer, `1`=Washer&Wiper, `2`=With after wipe |
| `2` (Android `3`) | `0xF0` | Intermittent time of rear wiper | `0`=0 sec, `1`=4 sec, `2`=8 sec, `3`=16 sec |
| `3` (Android `4`) | `0x0F` | Rear wiper Low speed mode | `0`=Disable, `1`=Enable |
| `3` (Android `4`) | `0xF0` | Auto fold mirror | `0`=Not Auto, `1`=Open Vehicle SPD, `2`=Open/Close by IG, `3`=OPN/CLS Keyless |
| `4` (Android `5`) | `0x0F` | Sensitivity for auto lamp | `0`=Level1 bright, `1`=Level2 bright, `2`=Level3, `3`=Level4 dark, `4`=Level5 dark |
| `4` (Android `5`) | `0xF0` | Auto lamp linked wiper | `0`=Disable, `1`=Enable |
| `5` (Android `6`) | `0x0F` | Room lamp delay timer with door | `0`=0 sec, `1`=7.5 sec, `2`=15 sec, `3`=30 sec, `4`=60 sec, `5`=120 sec, `6`=180 sec |
| `5` (Android `6`) | `0xF0` | Head lamp auto cut customize | `0`=Disable, `1`=Enable (A-spec.), `2`=Enable (B-spec.), `3`=Enable (C-spec.), `4`=Enable (D-spec), `5`=Enable (E-spec) |
| `6` (Android `7`) | `0x0F` | Interior lamp auto cut timer | `0`=Disable, `1`=3min, `2`=30min, `3`=60min |
| `6` (Android `7`) | `0xF0` | Auto door lock by vehicle speed | `0`=Disable, `1`=Relock, `2`=Not relock |
| `7` (Android `8`) | `0xF0` | Auto door unlock | `0`=Disable, `1`=Always(P pos), `2`=P/W unlock (P), `3`=Always(Lock pos), `4`=P/W unlock(Lock) |
| `8` (Android `9`) | `0x0F` | Door unlock mode | `0`=All Doors Unlock, `1`=Dr door Unlock |
| `8` (Android `9`) | `0xF0` | Power Door Unlock by Knob | `0`=Enable, `1`=Disable |
| `9` (Android `10`) | `0x0F` | Deadlock Button Operation | `0`=Twice, `1`=Once |
| `9` (Android `10`) | `0xF0` | Horn chirp by keyless | `0`=Not sound horn, `1`=Lock any time, `2`=Lock/auto ON, `3`=W lock any time |
| `10` (Android `11`) | `0x0F` | Buzzer answer back | `0`=Not sound buzzer, `1`=At KOS, `2`=At keyless, `3`=At Both |
| `10` (Android `11`) | `0xF0` | Timer lock timer | `0`=30 sec, `1`=60 sec, `2`=120 sec, `3`=180 sec |
| `11` (Android `12`) | `0x0F` | Alarm | `0`=Disable, `1`=Enable |
| `11` (Android `12`) | `0xF0` | Power window key off timer | `0`=0 sec, `1`=30 sec, `2`=180 sec, `3`=600 sec |
| `12` (Android `13`) | `0x0F` | Duration of pre-alarm | `0`=10 sec, `1`=6 sec |
| `12` (Android `13`) | `0xF0` | Multi mode | `0`=Disable, `1`=P/W:O&C, D/M:O&C, `2`=P/W:O&C, `3`=P/W:C, D/M:O&C, `4`=D/M:O&C, `5`=P/W:C |
| `13` (Android `14`) | `0x0F` | Panic alarm switch | `0`=Disable, `1`=Enable |
| `13` (Android `14`) | `0xF0` | Duration of horn chirp | `0`=Short, `1`=Long |
| `14` (Android `15`) | `0xF0` | KOS key detect out from window | `0`=Enable, `1`=Disable |
| `15` (Android `16`) | `0x0F` | KOS feature | `0`=Both enable, `1`=DoorEntry enable, `2`=ENG start enable, `3`=Both disable |
| `15` (Android `16`) | `0xF0` | KOS unlock disable time | `0`=0 sec, `1`=3 sec, `2`=5 sec |
| `16` (Android `17`) | `0x0F` | Remote ENG starter answer back | `0`=Disable, `1`=Enable |
| `16` (Android `17`) | `0xF0` | P/W down operation after IG OFF | `0`=Enable, `1`=Disable |
| `17` (Android `18`) | `0x0F` | P/W main SW during P/W locked | `0`=Enable, `1`=Disable |
| `17` (Android `18`) | `0xF0` | ACC power auto cut | `0`=Disable, `1`=30min, `2`=60min |
| `18` (Android `19`) | `0xF0` | Comfort flasher switch time | `0`=Normal, `1`=Long |
| `19` (Android `20`) | `0xF0` | Inteligent/Comfort washer custom | `0`=Disable, `1`=Enable |
| `20` (Android `21`) | `0x0F` | Interior illumination control | `0`=Same EXT lights, `1`=Independe.Normal, `2`=Independent late |
| `20` (Android `21`) | `0xF0` | Coming home light | `0`=Disable, `1`=15 sec, `2`=30 sec, `3`=60 sec, `4`=180 sec |
| `21` (Android `22`) | `0x0F` | Welcome light | `0`=Disable, `1`=Small lamp, `2`=Head lamp |
| `22` (Android `23`) | `0x0F` | Rear wiper(linked reverse gear) | `0`=Enable(R wip.ON), `1`=Enable(R/F wip.) |

---

## 4. Variant Coding Overview (`21 B0` / `3B B0`)

Variant coding contains **172 bit-packed fields** across bytes `0..40` (minimum `40` data bytes; `50` data bytes observed on `8637A644-B`) followed by a **4-byte ETACS trailer** at the end of the `61 B0` payload.

### Encoding rules
- **Single-byte bitfields**: `value = (data[byteIndex] & mask) >>> numberOfTrailingZeros(mask)`.
- **16-bit big-endian field (`mask = 0`)**: Bytes `7..8` store **`Tire circumference`** in millimeters as an unsigned big-endian 16-bit integer (e.g., `0x086B` = `2155 mm`).
- **4-byte trailer**: Always read live `21 B0` immediately before writing, slice off the trailing 4 bytes, and re-append those exact live 4 bytes untouched to the modified Variant payload before sending `3B B0`.

### Major functional groups (see [`EtacsCatalog.java`](../android/src/EtacsCatalog.java) for all 172 fields)
- **Vehicle & Powertrain (B0–B9, B11–B12, B14, B19–B20, B26, B30, B35, B37–B38)**: Vehicle line (`0x86` = ASX/RVR/Outlander Sport), model year, destination (`EUR`/`U.S.`/`JAPAN`/etc.), transmission, engine type, LHD/RHD, 4WD/transfer/differentials, tire circumference, AS&G, DPF, GSI.
- **Lighting & Visibility (B10, B13, B18, B20, B22–B24, B28–B29, B38–B39)**: DRL type & function, auto lamp / RLS, coming-home & welcome lights, front/rear fog lamps, headlamp beams & washers, auto-leveling & AFS/ACL, ESS, room lamp timers, front/rear wipers.
- **Mirrors, Windows & Roof (B15, B17, B19, B21–B22)**: `Fold mirror` (`B22 &0x20`), `Auto fold mirror` (`B19 &0x04`), power window type/doors, sunroof, electric slide doors.
- **Locks, Security & Access (B6, B10–B12, B16–B19, B22, B25–B27, B36, B38, B40)**: RKE keyless entry, KOS smart entry, immobilizer, door lock system, deadlock, auto door lock/unlock, multi-mode RKE, security alarm/siren/pre-alarm/sensor gain, panic alarm, horn type & chirp.
- **Cluster, Warnings & Displays (B30–B37)**: Temperature unit, language, fuel consumption scale, trip computer displays, seat belt reminder logic/flashing, frost warning threshold, service reminder schedule table, TPMS, cameras, display opening logo.

### `GEN2` (`8637A644`) hardware & firmware advisories
Diamond Controller displays inline warnings on hardware-dependent fields:
- **`ESS by stop lamp` / `ESS by turn lamp`**: Older `GEN2` ABS modules may not support Emergency Stop Signal; check for `U1417` after enabling.
- **`DRL type` (dimming modes)**: Require a dedicated DRL dimming relay and ETACS dimmer circuit.
- **`Auto lamp control` (RLS modes) & `Front wiper` (`Rain Sensitive`)**: Require a physical windshield rain/light sensor (`RLS`).
- **`AFS/ACL type` & `Head lamp auto leveling device`**: Require physical AFS headlights / body height sensors and leveling ECU.
- **`Remote engine starter`**: Requires the physical factory remote starter module.
- **`Variable Speed Alarm`**: Not supported by all early instrument cluster / ETACS revisions.

---

## 5. CAN / KWP2000 / ELM327 Protocol Reference

### Addressing & CAN channel setup
All vehicle communication uses **ISO 15765-4 CAN 11-bit, 500 kbit/s** (`ATTP6` / `ATSP6`).

| Channel | TX Header | RX Filter | Role |
| --- | --- | --- | --- |
| Engine OBD-II | `7DF` (functional) / `7E0` | `7E8` | Stationary safety gate (`01 00`, `01 0C` RPM = `0000`, `01 0D` speed = `00`), snapshots, live data, Mode `03`/`07`/`0A` |
| ETACS KWP2000 | `620` | `504` | Identification, Variant & Custom read/write, SecurityAccess, ETACS DTC read/clear, reboot |
| CAN Broadcast (DTC control) | `7DF` and `01C` | `001` | Pause (`85 02 FF 00 02`) / resume (`85 02 FF 00 01`) DTC storage across buses during Variant writes |

### Multi-ECU Read-Only Health Scan (`MultiEcuScan.java`, `v1.2.0`)
In addition to Engine OBD-II (`7E0 → 7E8`) and ETACS (`620 → 504`), **Scan all ECUs (read-only)** probes the following Mitsubishi ASX / GS-platform CAN diagnostic pairs (`ATST32` fast probe, `ATSTFF` on responding modules, `1A 87` / `22 F1 87` part read, KWP2000 `18 00 FF 00` with UDS `19 02 FF` fallback, and guaranteed `10 81` / `10 01` session close; strictly read-only — zero writes or clears):

| Module | TX Header | RX Filter | Fallback TX → RX |
| --- | --- | --- | --- |
| ETACS (Body Control) | `620` | `504` | — |
| Combination Meter (Cluster) | `6A0` | `514` | `782` → `783` |
| ABS / ASC | `784` | `785` | — |
| 4WD / AWC | `787` | `78F` | — |
| KOS / WCM / Immobilizer | `703` | `70B` | — |
| EPS (Electric Power Steering) | `796` | `797` | — |
| OSS (One-Touch Start) | `773` | `774` | — |
| AS&G (Auto Stop & Go) | `758` | `759` | — |
| SAS (Steering Angle Sensor) | `622` | `484` | — |
| Transmission (CVT / AT) | `7E1` | `7E9` | — |

Adapter initialization before ETACS communication (`VehicleCheck.SETUP` + `Etacs.SETUP`):

| Command | Purpose |
| --- | --- |
| `ATD`, `ATE0`, `ATM0`, `ATTP6`, `ATCAF1`, `ATH1` | Reset defaults, disable command echo, silence monitor, select CAN 11/500, enable auto-formatting and CAN headers |
| `ATSH620`, `ATCRA504` | Set ETACS transmit ID `620` and filter replies to `504` |
| `ATCFC1`, `ATFCSH620`, `ATFCSD30000A`, `ATFCSM1` | Configure automatic ISO-TP flow control for multi-frame RX |
| `ATAL`, `ATSTFF` | Allow long (>8-byte) CAN frames and set maximum receive timeout for slow EEPROM replies |

### Physical OBD-II Mode `09`, Mode `04` & Per-Module DTC Clear (`v1.2.0` – `v1.5.1`)
- **Mode `09` ECU Identification (`ObdVehicleInfo.java`)**: Switches to physical Engine addressing (`ATSH7E0`, `ATCRA7E8`, `ATAL`) so multi-frame ISO-TP replies from TCM or other ECUs never interleave, then queries `09 00` (supported bitmap), `09 02` (masked VIN), `09 04` (CALIDs), `09 06` (CVNs), and `09 0B` / `09 08` (Diesel/Spark In-Use Performance Tracking).
- **Per-Module DTC Clear (`VehicleCheck.clearModuleDtcs`, `MultiEcuScan.clearModuleDtcs`)**: Strictly stationary (`0 rpm`, `0 km/h`) and voltage-gated (`11.5–15.5 V`). Engine clears use physical `7E0 → 7E8` Mode `04` followed by Mode `03`/`07`/`0A` read-back; CAN modules use module-specific UDS (`10 03` → `14 FF FF FF` → `19 02 FF` → `10 01`) or KWP2000 (`10 92` → `14 FF 00` → `18 00 FF 00` → `10 81`), aborting immediately without transmitting `14 xx` if session open returns unresolved `7F 10 78` or a mismatched `50 xx` reply.

### One-Tap Vehicle Inspection & ELM327 Adapter Bench (`v1.3.0`)
- **Complete Vehicle Inspection (`InspectionReport.java`, `Mode.INSPECTION_REPORT`)**: Executes 4 read-only stationary steps: (1) Engine Sensor Snapshot (32 Mode `01` PIDs + gauge boost), (2) Emissions Readiness (`01 01`) & Freeze Frame (`02 02 00` + frozen PIDs), (3) Mode `09` ECU Info, and (4) Multi-ECU Health Scan. Aborts immediately if snapshot reports motion or loses RPM/speed, rechecks `01 0C`/`01 0D` from ECU `7E8` immediately before opening CAN module sessions, tracks coverage across all 4 steps, renders freeze-frame status and frozen values in both plain text and offline HTML5 independently of readiness availability, and stores a non-reversible SHA-256 `vehicleId` fingerprint in local Diagnostic History (never persisting raw VINs).
- **ELM327 Local Capability & Latency Profiler (`AdapterProfiler.java`, `Mode.ADAPTER_BENCH`)**: Sends **22 local `AT` commands** (zero OBD/CAN bus frames; works with ignition OFF) sharing `VehicleCheck.SETUP`, `Etacs.SETUP` (including `ATCFC1` and `ATFCSD30000A`), `Probe.isRecognisedId`, `ATCAF0`/`ATCAF1`, `ATR0`/`ATR1`, `ATAL`, `ATST32`, `ATSTFF`, and final `ATD`. Grades local Diagnostics vs ETACS Write support, stops immediately on incomplete serial prompts, runs cleanup strictly through prompt-guarded `queryCleanup`, and flags unconfirmed resets.
- **1.8L DI-DC Diesel Threshold Alerts & Readiness Assistant (`SensorAlerts.java`, `ReadinessAssistant.java`)**:
  - Live threshold alerts evaluate battery voltage (`< 11.5 V` critical / `< 11.8 V` warn / `> 15.2 V` critical / `> 14.9 V` warn), coolant (`>= 108 °C` critical / `>= 102 °C` warn), gauge boost (`>= +195 kPa` critical / `>= +175 kPa` warn, with explicit 1-byte OBD MAP `01 0B` 255 kPa ceiling saturation disclosure), EGR error (`|err| >= 30%` warn, debounced & gated on commanded EGR `>= 10%` during trips), DPF/catalyst temperature (`>= 750 °C` critical / `>= 550 °C` active DPF regen info), and fuel rail pressure (`>= 180 MPa` warn).
  - Live CSV logging (`LiveSessionLog.java`) uses a monotonic clock (`System.nanoTime()`) and tracks `totalFrames` independently of the 5,000-row CSV buffer cap so whole-session `sampleRateHz()` stays accurate.
  - Drive-Cycle & Readiness Assistant polls `01 01`, `01 30` (warm-ups since clear), `01 31` (distance since clear), `01 21` (distance with MIL on), `01 05` (coolant), `01 0D` (speed), and `01 0C` (RPM), deriving per-monitor badges strictly from the latest poll, separating past session completions from current readiness, clearing unavailable readings, and finalizing `STOPPED` with preserved error/timeout reasons on every exit.

### Read-Only Mode `21` Engine & ETACS / Body Live Data (`v1.5.0` – `v1.5.1`)
- **Mitsubishi 4N13 Enhanced Mode `21` (`EnhancedEngineScan.java`)**: Physically addresses Engine ECU `7E0 → 7E8` (`ATSH7E0`, `ATCRA7E8`, `ATCFC1`, `ATFCSH7E0`, `ATFCSD30000A`, `ATFCSM1`, `ATAL`) and issues strictly read-only `21 xx` (`ReadDataByLocalIdentifier`) probes across curated 4N13 functional groups (DPF & Exhaust, Air/Boost/EGR, Injectors & Rail, Switches/Relays) or a full `21 00`–`21 FF` read-only discovery sweep, plus a continuous **Live Byte/Bit Watch** with atomic per-cycle staging (no mixed partial cycles on stop) that highlights exact byte & bit transitions (`B[i]: xx→yy (b3:0→1)`) against baseline in real time. Falls back to read-only extended session (`10 03` / `10 92`) only on session-required NRCs (`7E`/`7F`/`22`/`11`), aborts on unresolved `7F 10 78` or mismatched `50 xx`, distinguishes cooperative Stop from real transport failures, and always closes (`10 01` / `10 81`) in `finally`. Raw payload bytes and NRCs are reported verbatim without fabricating unverified calibration scalings.
- **ETACS Live Data List & Companion Body Modules (`EtacsLiveData.java`)**: Opens KWP2000 `10 92` on ETACS (`620 → 504`), discovers responding read-only `21 xx` blocks (explicitly excluding coding tables `21 B0` Variant and `21 B2` Custom from live polling and rejecting empty `61 xx` payloads), and watches real-time switch/input bit transitions with compact per-bit `ToggleEvent` records before closing `10 81` in `finally`. Companion Body Snapshot additionally probes read-only `21 xx` blocks on Combination Meter (`6A0 → 514`, alt `782 → 783`), A/C ECU (`688 → 511`), TPMS (`600 → 500`), and ABS/ASC (`784 → 785`). Zero write (`3B`/`2E`), actuator (`30`/`31`), or `27` SecurityAccess frames are ever sent.

### KWP2000 services used on ETACS (`620` → `504`)

| Request | Positive reply | Notes |
| --- | --- | --- |
| `10 92` | `50 92` | Open extended diagnostic session (retry once if first attempt misses) |
| `10 81` | `50 81` | Return to default session (always sent in `finally`) |
| `1A 87` | `5A 87 ...` | Hardware identification: 2-byte diagnostic version at bytes `4..5` (`0x0013` = `19`), ASCII part number in last 10 bytes (`8637A644  `) |
| `1A 9C` | `5A 9C ...` | Software identification: ASCII software part in last 10 bytes (`8637A644-B`) |
| `1A 90` | `5A 90 <17B>` | ASCII VIN (kept local; never committed to Git) |
| `21 B0` | `61 B0 <data><4B>` | Read Variant coding (`50` data bytes + `4`-byte trailer on `8637A644-B`; read twice to verify stability) |
| `21 B2` | `61 B2 <data>` | Read Custom coding (`25` bytes on `8637A644-B`; read twice to verify stability) |
| `18 00 FF 00` | `58 <n> [b1 b2 st]*` | Read ETACS DTCs (`3` bytes per DTC; bit 7 of status = active vs. stored) |
| `14 FF 00` | `54 ...` | Clear ETACS DTCs (immediately followed by `18 00 FF 00` re-read) |
| `27 01` / `27 02 <4B>` | `67 01 <4B>` / `67 02 34` | SecurityAccess for Variant writes: for `8637A640`–`8637A647`, each 16-bit half of the 32-bit seed computes `((half * 133) + 9990) & 0xFFFF` |
| `3B B2 <25B>` | `7B B2` | Write Custom coding via segmented ISO-TP TX |
| `3B B0 <50B+4B>` | `7B B0` | Write Variant coding + preserved 4-byte trailer via segmented ISO-TP TX |
| `11 01` | *(reboots)* | Hard reset ETACS after Variant write; poll `10 92` until ETACS comes back online |

### Multi-frame ISO-TP TX over ELM327
Standard ELM327 v1.5 adapters cannot reliably transmit >7-byte CAN frames in default mode. Diamond Controller segments `3B B2` (`27` bytes = `4` frames) and `3B B0` (`56` bytes = `9` frames) manually (`IsoTp.segmentFrames` & `Etacs.sendSegmentedWrite`):

1. Switch adapter to raw blind TX: `ATAT0`, `ATCAF0`, `ATST03`, `ATR0`.
2. Send **First Frame** (8 bytes): `10 <len>` + first 6 payload bytes, then pause `10 ms`.
3. Send **Consecutive Frames** (8 bytes each, zero-padded): `21..2F, 20..` + 7 payload bytes each.
4. Re-enable RX (`ATR1`) and parse any immediate reply; if empty or `7F 3B 78` (*ResponsePending*), set `ATST73` and poll up to 6 times with raw TesterPresent (`02 3E 02`), ignoring `7E 02` echoes.
5. Always restore `ATAT1`, `ATFCSM1`, `ATCAF1`, `ATR1`, `ATSTFF` in `finally`; if formatting recovery fails, suppress fallback retries and `10 81` session close so raw unframed bytes are never transmitted under `ATCAF0`.
6. For Custom writes (`3B B2`), if segmented TX returns no reply (and formatting recovery succeeded), retry once using direct `ATCAF1` auto-format, then **always** verify with a live `21 B2` read-back (flagging lost/pending confirmation with mutated live bytes as `uncertain`).

### Variant write (`3B B0`) strict sequence
1. Verify battery `11.5–15.5 V`, `0 RPM`, `0 km/h`, live part match, and exact Variant length.
2. Preserve the live 4-byte trailer from fresh `21 B0`.
3. Disable DTC storage across CAN buses (`85 02 FF 00 02` on `7DF` and `01C`, `1 s` pause each) and wrap the write in a `finally` block that **always** sends `85 02 FF 00 01` to re-enable DTC storage even on error or SecurityAccess denial (falling back to explicit ISO-TP PCI-framed `05 85 02 FF 00 01 00 00` if `ATCAF1` cannot be restored).
4. Re-open `10 92`, run `27 01`/`27 02` SecurityAccess, and transmit segmented `3B B0 <variant><trailer>`.
5. Re-enable DTC storage (`85 02 FF 00 01`), send `11 01` reboot (treating `7F 11 78` *ResponsePending* as reboot-in-progress rather than a definitive rejection), poll `10 92` until ETACS returns, read back `21 B0`, `21 B2`, and `18 00 FF 00`, and close `10 81`.
6. **Important**: Writing Variant coding typically **resets Custom coding inside ETACS** — always restore or re-check your `.cuf` backup afterward.

### Common KWP2000 Negative Response Codes (`7F <svc> <nrc>`)

| NRC | Meaning | Likely cause / action |
| --- | --- | --- |
| `0x11` | Service not supported | Wrong ECU header or service unsupported in current session |
| `0x12` | Sub-function not supported | ECU does not support the requested sub-function |
| `0x22` | Conditions not correct | Ignition off, engine running, vehicle moving, or invalid state |
| `0x31` | Request out of range | Option value or coding combination rejected by ETACS firmware |
| `0x33` | Security access denied | `27 01`/`27 02` unlock required before Variant write |
| `0x35` | Invalid key | SecurityAccess key mismatch (do not retry blindly) |
| `0x36` | Exceeded number of attempts | Security lockout timer active — cycle ignition and wait before retrying |
| `0x78` | Response pending | Normal during EEPROM write; keep listening / send TesterPresent (`3E 02`) |

---

## 6. `.kon` and `.cuf` Backup File Format

Diamond Controller reads and writes standard **1,233-byte** space-padded ASCII files with a leading UTF-8 BOM, interoperable with MMCodingWriter and MUT Coding Mitsubishi (`CodingFile.java`):

| Byte offset | Length | Content |
| --- | --- | --- |
| `0..2` | `3` | UTF-8 BOM (`EF BB BF`; reader also tolerates BOM-less files via `-3` shift) |
| `5` | up to 17 | Vehicle VIN (ASCII) |
| `68` | `2` | Model year code derived from VIN character 10 (e.g. `12`) |
| `83` | `19` | Timestamp (`yyyy/MM/dd HH:mm:ss`) |
| `135` | `17` | Format marker `23030103000000D82` |
| `165` | `8` | ETACS part number (e.g. `8637A644`) |
| `203` | up to 512 | Primary coding payload as uppercase ASCII hex (`100` chars for 50-byte `.kon`, `50` chars for 25-byte `.cuf`) |
| `715` | up to 512 | Duplicate backup copy of the coding hex payload |
| `1227..1230` | `4` | Uppercase hex **CRC-16/X25** (`poly = 0x8408` reflected, `init = 0xFFFF`, `xorout = 0xFFFF`) computed over the primary hex string padded with ASCII spaces to `512` bytes |

Diamond Controller rejects oversized or newline-corrupted coding files and blocks restoring any `.kon`/`.cuf` file whose CRC-16 fails, whose primary and secondary copies differ, or whose ETACS part is missing/unsupported. The standalone offline browser tool ([`tools/compare.html`](../tools/compare.html) + [`tools/etacs.js`](../tools/etacs.js)) implements the same CRC-16/X25 and dual-copy checks, decodes all 172 Variant and 40 Custom fields, accepts pasted reports or raw hex, rejects duplicate bank blocks, and surfaces copy-disagreement, missing-CRC, CRC-failure, unsupported-part, missing-part, and part-mismatch warnings even when primary payloads match.

---

## 7. Verification History (2012 ASX `8637A644-B` & Virtual-Adapter Releases)

| Build | Observation | Scope |
| --- | --- | --- |
| `0.4` | Bluetooth Classic adapter reported `ELM327 v1.5`, `OBDII to RS232 Interpreter`, `AUTO ISO 15765-4 CAN 11/500` | On-vehicle connection framing verified |
| `0.5` | Engine ECU `7E8` reported `0 rpm` at ignition ON, `846 rpm` at idle, and 26 supported Mode 01 PIDs | On-vehicle engine communication verified |
| `0.6` | All 26 snapshot readings, live voltage (`ATRV` + PID `42`), and Mode `03` stored codes (none on `7E8`) | On-vehicle engine OBD read-only diagnostics |
| `0.7` | `1A 87` and `1A 9C` replied on `504` | On-vehicle ETACS `8637A644` / `8637A644-B` identified |
| `0.8.0`–`0.8.1` | Duplicate `21 B2` reads returned identical 25-byte Custom payloads | On-vehicle stable Custom baseline |
| `0.9.0` | `10 92`, `1A 90` (17-char VIN), duplicate `21 B0` (`50` data + `4` trailer bytes), duplicate `21 B2` (`25` bytes), `18 00 FF 00` (`0` ETACS DTCs), clean `10 81` close; all 172 Variant + 40 Custom fields decoded cleanly and exported to CRC-verified `.kon`/`.cuf` backups | On-vehicle full read-only ETACS profile & backup verified |
| `1.0.0` | Segmented `3B B2` Custom write changed `Auto fold mirror` (`B3 &0xF0`) from `0x3` (`OPN/CLS Keyless`) to `0x0` (`Not Auto`), verified by `21 B2` read-back and physical lock/unlock + cabin switch test | On-vehicle end-to-end Custom write verified |
| `1.1.2` – `1.2.0` | Hardened ETACS write/backup/framing safety (`#1–#69`), Multi-ECU Health Scan, Per-Module DTC Clear, Mode `09` ECU Info, Readiness & Freeze Frame, Battery/Cranking/Alternator Test, Backup Library & Cherry-Pick, and Diagnostic History | Verified via automated JVM virtual-adapter tests, Node comparator tests & API-23 DEX audit |
| `1.3.0` | Workshop & Inspection Suite (HTML5 Vehicle Inspection Report, ELM327 Adapter Bench Profiler, 1.8L DI-DC Diesel Live Alerts & Monotonic CSV stats, Direct Backup-to-Backup Diff + offline browser `.kon`/`.cuf` 172-field parity, Emissions Drive-Cycle & Readiness Assistant) and audit hardening (`#71–#81`) | Verified via automated JVM virtual-adapter tests, Node simulated-DOM tests & API-23 DEX audit |
| `1.3.1` | 100%-complete Inspection & standalone Health Reports with native Vector PDF 1.4, HTML5, Markdown & Text export and audit hardening (`#85–#96`) | Verified via automated JVM virtual-adapter tests, PDF xref/bounds checks & API-23 DEX audit |
| `1.4.0` | Continuous OBD-II (32 PIDs) + GPS Trip Recorder, Foreground Service, 10 s Ignition-OFF auto-stop (AS&G safe), `#DCTRIP-2` Trip Vault, native Route Heatmaps, 5-format Trip Reports (HTML5, PDF 1.4, Markdown, CSV, GPX 1.1), and full audit hardening (`#97–#122`) | Verified via automated JVM virtual-adapter tests (Sections 1–30), Node HTML5 VM harness, Android 35 deprecation check & API-23 DEX audit |
| `1.4.1` | 4N13 boost/voltage/EGR/MAF calibration, paired fuel-distance coverage (`#DCTRIP-3`), date-line & zoom-independent OSM map projection, and full audit hardening (`#125–#150`) | Verified via automated JVM virtual-adapter tests (Sections 1–32), signed Release APK build & API-23 DEX audit |
| `1.5.0` | Strictly read-only 4N13 Enhanced Mode `21` diagnostics + Live Byte/Bit Watch, ETACS Live Data List (`21 xx`) & Companion Body Modules Snapshot, interactive pinch-zoom/pan/tap-to-inspect `TripMapView`, `#DCTRIP-3` Trip Notes & Tags, Multi-Trip Trends & DPF Regen Analytics, hardened `.zip` Trip Vault backup/restore, and audit hardening (`#151–#171`) | Verified via automated JVM virtual-adapter tests (Sections 1–34), Node tests, Android 35 deprecation check & API-23 DEX audit |
| `1.5.1` | One-tap compressed Trip Report archive (`.zip` containing all 5 formats), embedded offline OSM map + `file://` mirror fallback + fixed-slot sample-and-hold timeline HUD in HTML5 reports, retained rotation-safe async exports & active streaming ZIP protection, synchronized RFC 9111 `TileCacheCore`, and comprehensive audit hardening (`#173–#261`) | Verified via automated JVM virtual-adapter tests (Sections 1–37), Node `etacs.test.cjs` + HTML5 JS verification, Android SDK 35 signed build (0 deprecation warnings) & API-23 `dexdump` audit (0 forbidden calls) |

Supported Mode 01 PIDs observed on the 2012 ASX 1.8L DI-DC engine ECU (`7E8`):

```text
01 04 05 0B 0C 0D 0F 10 11 1C 1F 21 23 2C 2D 30 31 33 3C 42 45 49 4A 4C 4D 4E
```

---

## 8. Safety, Troubleshooting & Recovery

1. **Pre-write checklist**: Parking brake ON, ignition ON, engine OFF (`0 RPM`, `0 km/h`), headlights/heavy loads OFF, and battery voltage `11.5–15.5 V` (use a battery maintainer if doing multiple Variant writes).
2. **Always back up first**: Export both `.kon` and `.cuf` before editing; Diamond Controller also automatically saves timestamped live pre-write copies (`auto-<part>-<timestamp>.kon`/`.cuf`) to **`Downloads/DiamondController/`** on Android 10+ (or `Android/data/app.asx.adaptercheck/files/backups/` on Android 6–9) right before every write or restore so they remain accessible in any file manager and survive app uninstalls.
3. **If a setting triggers a warning light or DTC** (e.g. `U1417` after enabling ESS or `B222C` coding incomplete):
   - Restore your original `.kon` (and `.cuf`) via **Restore backup (`.kon` / `.cuf`)**.
   - Run **Clear ETACS trouble codes** (`14 FF 00`) and verify `0` DTCs remain.
   - Cycle ignition OFF for 15 seconds, then back ON.
4. **If an ELM327 adapter stops responding mid-session**: Power-cycle (unplug and replug) the adapter before reconnecting.
5. **Workshop manual references**:
   - [ETACS customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM)
   - [M.U.T.-III data list](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM) & [ETACS diagnostic trouble codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)
   - [Mirror settings](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) & [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM)

Keep vehicle reports, VINs, signing keys, and `.kon`/`.cuf` backups private and out of Git.
