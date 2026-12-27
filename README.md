# Diamond Controller

Diamond Controller is an independent Android diagnostic and ETACS coding tool for a 2012 Mitsubishi ASX (unaffiliated with Mitsubishi Motors). The goal is to safely inspect, back up, and eventually edit all supported ETACS **Variant** and **Custom** settings (including **Auto fold mirror**). **Phase 1 (`0.9.0`) is strictly read-only** — there is no fault clearing or coding write command in this build.

## Android 0.9.0 (Phase 1 — Read-only full Variant & Custom decoder)

- **Full ETACS read**: Opens extended session `10 92`, identifies the ETACS part (`1A 87`), software (`1A 9C`), and VIN (`1A 90`), reads **Variant** (`21 B0`, preserving the 4-byte trailer) and **Custom** (`21 B2`) twice each to verify consistency, checks ETACS trouble codes (`18 00 FF 00`), and closes back to default session (`10 81`).
- **Decoded inspector & backups**: Decodes all **172 Variant** and **40 Custom** settings for the `8637A640`–`8637A647` ETACS family with live search filtering, exports standard CRC-16 `.kon` (Variant) and `.cuf` (Custom) backups, and loads saved `.kon`/`.cuf`/`.txt` files offline.
- [Build, test and verification instructions](android/README.md). Earlier archived APK: [0.8.1 upload](https://github.com/Pnakotic/diamond-controller/blob/794b0be22a9f5b552523ece649feeec09b0de8d6/Diamond-Controller-0.8.1.apk) on `recover-081`.

The app connects to a paired Bluetooth Classic serial adapter. It checks the adapter, reads advertised engine data, shows sequential live readings, checks stored emissions codes, identifies ETACS, reads/decodes Variant + Custom coding and ETACS DTCs, and exports/compares reports and `.kon`/`.cuf` backups locally. No simulator is packaged in this build.

## Research and comparison

Two field sessions on the 2012 ASX returned identical 25-byte Custom payloads on module `8637A644`, software `8637A644-B`, diagnostic version 19 (`GEN2`). Offline inspection of public `MmcElmReader.apk` `0.256` established the full 172-field Variant (`21 B0`) and 40-field Custom (`21 B2`) coding map for the `8637A640`–`8637A647` family, including **Auto fold mirror** at Custom `byte[3]` high nibble (`0xF0`: `0 = Not Auto`, `1 = Open Vehicle SPD`, `2 = Open/Close by IG`, `3 = OPN/CLS Keyless`).

- [ETACS field notes](docs/etacs.md) cover the adapter and engine checks, ETACS replies, workshop codes and validation checklist.
- [MMC ELM Reader compatibility](docs/mmc-elm-reader.md) documents the `GEN2` match, verified 0.256 Variant/Custom field map, protocol sequence, and hardware advisories.
- [MMCodingWriter 2.3 inspection](docs/mmcodingwriter.md) covers the built-in editor, the Enigma detection and the difference between variant (`.kon`) and custom (`.cuf`) files.
- [Decode and compare saved reports](tools/compare.html) locally. Open `tools/compare.html` with `tools/etacs.js` alongside it to decode all 40 Custom settings from a single report (or 50-char hex) or compare two reports. Run `node tools/etacs.test.cjs` to check the decoder and comparator with synthetic data.

Android's raw byte diff shows both 0-based and 1-based byte positions; the browser tool uses 0-based offsets after `61 B2`.

The [historical browser planner](planner/index.html) has the 0.3.0 simulation and reference tables. It runs separately.

## Next steps

1. Decode your saved 25-byte ASX report offline in [`tools/compare.html`](tools/compare.html) or Android's **Inspect saved file** to verify all 40 decoded Custom values match the car.
2. Run **Read ETACS Variant + Custom** on the 2012 ASX (ignition ON, engine off), verify the 172 decoded Variant fields and ETACS DTCs, and save timestamped `.kon` and `.cuf` backups.
3. Proceed to **Phase 2**: interactive Custom + Variant editor with `GEN2` safety warnings, mandatory backup gate, segmented ISO-TP writes (`3B B2` and `3B B0` with `27 01`/`27 02` SecurityAccess, `85 02` DTC suppression, `11 01` reboot), read-back verification, and one-tap restore.

Keep vehicle identifiers, diagnostic logs, signing keys and configuration backups out of Git.

## Workshop references

The planner links to the 2012 ASX workshop manual hosted by JDMFSM. Mitsubishi describes these functions using M.U.T.-III diagnostic equipment.

- [ETACS customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM)
- [Data list](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM) and [diagnostic codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)
- [Mirror settings](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) and [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM)
