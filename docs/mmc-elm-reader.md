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

## What to look for next

1. Search the feature and field-note files for `mirror`, `fold`, `зеркал` and `складыв`. Keep the enclosing JSON path, identifier, option labels and any generation restrictions together. Look up matching identifiers in the compatibility rules.
2. Distinguish the equipment capability from the **Custom** preference. Compare the candidate labels with the [ASX workshop options](etacs.md#asx-etacs-field-notes). The desired behaviour is **Not Auto** with the cabin switch retained.
3. If an explicit field definition appears, record its units, numbering convention and applicable profile. Android byte 1 equals browser offset 0. Do not infer a value from the order of options in a menu.
4. Validate any candidate with [independent labelled observations](etacs.md#how-to-establish-a-mirror-mapping). No vehicle write or change to Diamond Controller's profile checks follows from this finding.

Keep the APK, extracted third-party files and vehicle exports local. Record only the relevant observations and their provenance here.
