# MMC ELM Reader and the ASX GEN2 profile

**Finding, 27 December 2026.** The owner's Linux inspection of `MmcElmReader.apk` places both identifiers read from the 2012 ASX in the same `GEN2` compatibility group. The open question is which field, if any, in the [25-byte Custom response](etacs.md#how-to-read-the-etacs-report) represents the automatic mirror preference.

## Evidence for GEN2

The file `assets/etacs_compat.json` reports schema version 2. Its Russian description says these are software and hardware compatibility rules for MMC ELM's beginner mode. In the owner's extracts, the generation title is `Переходный 10MY (2009–2010)` (transitional model year 2010). The date range labels an ETACS family. The car remains a 2012 ASX.

| Vehicle evidence | Lookup in the asset | What matched |
| --- | --- | --- |
| `1A 87` → `8637A644` | `partPrefixes` | The list contains the complete part number. |
| `1A 9C` → `8637A644-B` | `swPrefixes` | The software identifier starts with `8637A644`. |
| Diagnostic version `19` | No rule verified for this value | Keep this as a separate observation. |

The later generation lookup printed `ID: GEN2` for the hardware entry. The earlier excerpt showed both prefix lists in that group. A prefix match leaves the `-B` suffix unresolved. The excerpts establish neither feature availability for this particular revision nor a verified mirror field ID, offset, mask or value.

## What the developer documents

The [project README](https://github.com/krupnfs/MMC-ELM327-releases/blob/a1f9f4192835fdfed08a494309ef281e38fbcb35/README.md) lists ASX families, Android, Bluetooth Classic ELM327 and support for previously saved `.kon` and `.cuf` files. It distributes compiled builds. The [0.166 release notes](https://github.com/krupnfs/MMC-ELM327-releases/releases/tag/0.166) explain that firmware informs generation selection, feature restrictions and warnings. [Version 0.172](https://github.com/krupnfs/MMC-ELM327-releases/releases/tag/0.172) lists support additions by individual part number and coding type. This is why a family match alone is insufficient to confirm a particular option.

The [release manifest](https://github.com/krupnfs/MMC-ELM327-releases/blob/a1f9f4192835fdfed08a494309ef281e38fbcb35/version.json) pointed to [0.256](https://github.com/krupnfs/MMC-ELM327-releases/releases/tag/0.256), published 25 December 2026. The README still mentioned 0.218. GitHub lists the 0.256 asset as 7,469,571 bytes with SHA-256 `ef357ff2ce39157a775d15deeaab4cd86aecc2209878d599881e59d54e3577f6`. This is a reference for comparison. The exact build of the locally inspected APK remains unverified.

## Asset inventory

The owner listed the following files using Python's ZIP reader. Only the compatibility excerpts and generation result have been verified from the shared output. The other filenames give us places to look.

| Path under `assets/` | Question |
| --- | --- |
| `etacs_compat.json` | Are there feature-specific exceptions for GEN2 or the exact firmware? |
| `features.en.json`, `features.json` | Which identifier, if any, connects the English and Russian names for Auto fold mirror? |
| `field-notes.en.json`, `field-notes.json` | Does the same identifier describe the four Custom options or a separate Variant capability? |
| `lang/en.json`, `lang/ru.json` | Are matches translations of UI labels only? |
| `reference/blocks/etacs.json`, `reference/blocks/body_electronics.json` | Do the references describe coding fields or only equipment and connectors? |

The inventory also includes `dtc-catalog.txt`, circuit references, fuse and ground locations, other ECU blocks and harness references. A diagnostic trouble code or connector number cannot establish a Custom byte offset.

## Repeat the check locally

From the directory containing the APK, run the following Python 3 snippet. It reads a single ZIP entry without installing the application, extracting files or connecting to a vehicle. It checks both prefixes in the same generation record and prints every match. This reproduces the observed prefix comparison, without assuming the app's rule precedence.

```sh
python3 - <<'PY'
import hashlib, json, zipfile
from pathlib import Path

apk = Path("MmcElmReader.apk")
print("SHA-256", hashlib.sha256(apk.read_bytes()).hexdigest())
with zipfile.ZipFile(apk) as archive:
    rules = json.loads(archive.read("assets/etacs_compat.json"))
print("Schema", rules["version"])
for group in rules["generations"]:
    parts = [p for p in group.get("partPrefixes", []) if p and "8637A644".startswith(p)]
    software = [p for p in group.get("swPrefixes", []) if p and "8637A644-B".startswith(p)]
    if parts and software:
        print(group["id"], group["title"], parts, software)
PY
```

## Verified findings from release 0.256

Inspection of the public release `0.256` APK (`SHA-256 ef357ff2ce39157a775d15deeaab4cd86aecc2209878d599881e59d54e3577f6`, kept outside Git) located the explicit ETACS coding tables and ELM327 CAN protocol for the `8637A640`–`8637A647` family (which directly includes `8637A644`):

- **Custom coding (`21 B2` → `61 B2`)**: 40 nibble-packed fields across zero-based bytes `0..22` (masks `0x0F` and `0xF0`; value `15` / `0xF` = `Cannot select`). **Auto fold mirror** maps to zero-based `byte[3]` high nibble (`0xF0`, Android byte 4): `0 = Not Auto`, `1 = Open Vehicle SPD`, `2 = Open/Close by IG`, `3 = OPN/CLS Keyless`, `15 = Cannot select`.
- **Variant coding (`21 B0` → `61 B0`)**: 172 bit-packed fields across bytes `0..40` (minimum 40 data bytes, followed by a 4-byte trailer preserved untouched on write; bytes `7..8` store 16-bit big-endian `Tire circumference` in mm). Mirror capability fields sit at `byte[19]` mask `0x04` (`Auto fold mirror`: `0 = SPD/Not present`, `1 = Keyless/KOS`) and `byte[22]` mask `0x20` (`Fold mirror`: `0 = Disable`, `1 = Enable`).
- **Session & DTC commands (`620` → `504`)**: Extended session `10 92` (close with `10 81`), VIN `1A 90`, Variant `21 B0`, Custom `21 B2`, and ETACS trouble codes `18 00 FF 00` → `58 <count> [hi lo status]*`.
- **Backup file format**: Standard 1,233-byte UTF-8 BOM fixed-offset `.kon` (Variant) / `.cuf` (Custom) format with duplicated uppercase ASCII hex payloads and a trailing CRC-16/X25 (`0x8408`).
- **`GEN2` (`8637A644`) advisories**: `assets/etacs_compat.json` flags hardware/module dependencies (e.g. `ESS` on early ABS modules may log `U1417`, dimming DRL requires a dimmer relay/circuit, `RLS` auto-lamp/wiper modes require a windshield rain/light sensor, `AFS`/`leveler`/`remote-start` require physical hardware, and `KOS` walk-away lock targets later `8637B...` units).

## What to verify next

1. Decode the saved 2012 ASX Custom report offline in [the browser tool](../tools/compare.html) or the Android app's **Inspect saved file** action and confirm all 40 decoded Custom fields match the vehicle's observed behaviour (including `byte[3]` high nibble for **Auto fold mirror**).
2. Run a read-only **Read ETACS Variant + Custom** session on the vehicle with ignition ON and engine off to capture and back up both `.kon` (Variant) and `.cuf` (Custom) files and verify the 172 decoded Variant fields and ETACS DTCs before enabling Phase 2 writes.
3. Remember that writing Variant coding (`3B B0`) requires SecurityAccess (`27 01`/`27 02`), DTC suppression (`85 02`), trailer preservation, and an ETACS reboot (`11 01`), and resets Custom coding inside ETACS.

Keep the APK, extracted third-party files and vehicle exports local. Record only the relevant observations and their provenance here.
