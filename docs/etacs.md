# ASX ETACS field notes

On 27 December 2026 a 2012 EUR LHD 4WD 1.8L DI-DC 6MT Mitsubishi ASX (`8637A644` / `8637A644-B`, diagnostic version `19`) completed both full read-only Variant + Custom verification (`0.9.0`) and a verified live Custom coding write (`1.0.0`). **The Auto fold mirror field is now verified on-vehicle**: Custom zero-based `byte[3]` high nibble (`0xF0`, Android byte 4) changed from `0x3` (`OPN/CLS Keyless`) to `0x0` (`Not Auto`) via segmented KWP2000 `3B B2`, verified by `21 B2` read-back, stopping automatic mirror folding while retaining normal cabin-switch operation.

The [workshop customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM) calls the setting **Auto fold mirror**. The [mirror checks](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) list the available behaviours, which match the verified Custom `B3 &0xF0` values:

| Custom `B3 &0xF0` value | Manual option | Verified behaviour |
| --- | --- | --- |
| `0` (`0x0`) | Not Auto | No automatic synchronisation on lock/unlock; cabin switch works normally (verified on 2012 ASX). |
| `1` (`0x1`) | Open Vehicle SPD | Unfold on reaching speed. |
| `2` (`0x2`) | Open/Close by IG | Follow ignition. |
| `3` (`0x3`) | OPN/CLS Keyless | Follow keyless locking and unlocking (factory state observed on 2012 ASX). |
| `15` (`0xF`) | Cannot select | Unavailable for current Variant/equipment configuration. |

## Custom vs. Variant mirror fields

[MMC ELM Reader's compatibility rules](mmc-elm-reader.md) group `8637A644` under `GEN2` (`8637A640`–`8637A647` catalog). On this 2012 ASX:
- **Custom** `Auto fold mirror` (`B3 &0xF0`) controls automatic lock/unlock folding without touching Variant coding or rebooting ETACS.
- **Custom** `Multi mode` (`B12 &0xF0`) separately controls double-press remote mirror folding (`0x4 = D/M:O&C`, `0x0 = Disable`).
- **Variant** `Fold mirror` (`B22 &0x20 = 1`, `Enable`) and `Auto fold mirror` (`B19 &0x04 = 1`, `Keyless/KOS`) remain enabled so the electric folding hardware and cabin switch keep working.

## What the vehicle returned

The evidence comes from owner-supplied app reports. Keep raw vehicle hex exports, VINs, and `.kon`/`.cuf` backups private and out of Git.

| Build | Observation | Scope |
| --- | --- | --- |
| 0.4 | Bluetooth Classic adapter reported ELM327 v1.5, OBDII to RS232 Interpreter, AUTO ISO 15765-4 CAN 11/500 | Connection banner framing verified. |
| 0.5 | Engine ECU `7E8` reported 0 rpm at ignition on, 846 rpm at idle, and 26 supported PIDs | Confirms engine communication. |
| 0.6 | All 26 snapshot readings returned; live voltage (`ATRV` + PID `42`) and Mode `03` stored codes checked (none on `7E8`) | Engine OBD read-only diagnostics. |
| 0.7 | `1A87` and `1A9C` elicited identification replies on `504` | ETACS `8637A644` / `8637A644-B` identified. |
| 0.8.0 and 0.8.1 | Duplicate `21B2` reads returned identical 25-byte Custom payloads | Established stable Custom baseline. |
| 0.9.0 | Extended session `1092`, `1A90` (17-char VIN), duplicate `21B0` Variant read (50 data bytes + 4-byte trailer), duplicate `21B2` Custom read (25 bytes), `1800FF00` (0 ETACS DTCs), clean `1081` close; all 172 Variant + 40 Custom fields decoded cleanly and exported to CRC-verified `.kon`/`.cuf` backups | Full read-only ETACS profile & baseline backup confirmed. |
| 1.0.0 | Segmented `3BB2` Custom write changed `Auto fold mirror` (`B3 &0xF0`) from `0x3` (`OPN/CLS Keyless`) to `0x0` (`Not Auto`), verified by `21B2` read-back and on-vehicle lock/unlock + cabin switch test | End-to-end Custom coding write verified on 2012 ASX. |

Supported Mode 01 PIDs from the engine ECU, in hexadecimal

```text
01 04 05 0B 0C 0D 0F 10 11 1C 1F 21 23 2C 2D 30 31 33 3C 42 45 49 4A 4C 4D 4E
```

## How to read the ETACS report

The adapter uses 11-bit CAN at 500 kbit/s (`ATSP6`/`ATTP6`) with transmit header `620` and receive filter `504`. The engine response ID `7E8` belongs to the initial stationary check (`0 RPM`, `0 km/h`).

| Adapter settings acknowledged with OK | Role in this session |
| --- | --- |
| `ATSH620`, `ATCRA504` | Set the transmit header and filter received frames. |
| `ATCFC1`, `ATAL` | Enable automatic CAN flow control and long (>8-byte) ISO-TP frames. |
| `ATFCSH620`, `ATFCSD30000A`, `ATFCSM1` | Configure the flow-control header, data and mode for multi-frame responses. |

| Request | Positive reply prefix | Verified content on `8637A644-B` |
| --- | --- | --- |
| `10 92` / `10 81` | `50 92` / `50 81` | Open extended diagnostic session / return to default session. |
| `1A 87` | `5A 87` | 22 bytes including prefix. ASCII part number `8637A644`, diagnostic version `19`. |
| `1A 9C` | `5A 9C` | 21 bytes including prefix. ASCII software part `8637A644-B`. |
| `1A 90` | `5A 90` | 17-character ASCII VIN (kept out of Git). |
| `21 B0` | `61 B0` | 54 payload bytes: 50 Variant data bytes + 4-byte trailer (preserve trailer untouched on `3B B0` write). |
| `21 B2` | `61 B2` | 25 Custom data bytes (40 nibble-packed fields). |
| `18 00 FF 00` | `58 <count>` | ETACS trouble codes (0 DTCs observed). Clear with `14 FF 00` → `54`. |
| `3B B2 <25B>` | `7B B2` | Write Custom coding via segmented ISO-TP TX (verified on-car). |
| `3B B0 <50B+4B>` | `7B B0` | Write Variant coding after `85 02` DTC suppression and `27 01`/`27 02` SecurityAccess, followed by `11 01` ETACS reboot (resets Custom coding). |

## Backup files (`.kon` and `.cuf`)

Diamond Controller exports and imports standard 1,233-byte UTF-8 BOM Mitsubishi coding backups:
- **`.kon`**: Variant coding backup (50 bytes on this `8637A644-B` ASX), with duplicated uppercase ASCII hex payloads and a trailing CRC-16/X25 (`0x8408`).
- **`.cuf`**: Custom coding backup (25 bytes on this `8637A644-B` ASX), using the same layout and CRC-16/X25 check.

Both formats interoperate with MMCodingWriter / MUT Coding Mitsubishi and can be inspected, compared, or restored offline in the Android app or decoded in [the browser tool](../tools/compare.html).

## Three different kinds of codes

- **Diagnostic requests** such as `21 B2` / `3B B2` (Custom) and `21 B0` / `3B B0` (Variant) identify read/write exchanges.
- **[M.U.T.-III data items](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM)** 241 (Hold mirror open), 242 (Hold mirror close) and 267 (Mirror switch) are display references for signals.
- **[ETACS trouble codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)** describe faults (for example B210A, B210B, B222C coding incomplete, U0100, U0231). Read them via `18 00 FF 00` and clear if needed via `14 FF 00`.

## Coding safety checklist

1. Always park with the parking brake on, ignition ON, engine off (`0 RPM`, `0 km/h`), and healthy battery voltage (`11.5–15.5 V`).
2. Save and keep verified `.kon` (Variant) and `.cuf` (Custom) backups before writing any change.
3. Prefer **Custom** writes (`3B B2`) whenever a setting lives in Custom (such as `Auto fold mirror` at `B3 &0xF0`) — no SecurityAccess or ETACS reboot is required.
4. For **Variant** writes (`3B B0`), follow the [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM), expect ETACS to reboot (`11 01`) and reset Custom coding, restore your `.cuf` backup afterward if needed, and check ETACS DTCs.

Keep vehicle reports, VINs, signing keys, and `.kon`/`.cuf` backups private and out of Git. See also [MMC ELM Reader notes](mmc-elm-reader.md) and [MMCodingWriter inspection](mmcodingwriter.md).
