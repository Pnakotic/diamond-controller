# Diamond Controller

Diamond Controller is an independent Android diagnostic and ETACS coding editor for a 2012 Mitsubishi ASX (unaffiliated with Mitsubishi Motors). It reads, decodes, backs up, edits, and safely writes all supported ETACS **Variant** (172 fields) and **Custom** (40 fields) settings for the `8637A640`–`8637A647` ETACS family over a Bluetooth Classic ELM327 adapter.

## Android 1.0.0 (Phase 2 — Full Custom & Variant ETACS Editor)

- **Full ETACS read & decode**: Opens extended session `10 92`, identifies module (`1A 87`), software (`1A 9C`), and VIN (`1A 90`), compares duplicate Variant (`21 B0`, preserving the 4-byte trailer) and Custom (`21 B2`) reads, and reads ETACS trouble codes (`18 00 FF 00`). Verified live on a 2012 EUR 4WD 1.8L DI-DC 6MT ASX (`8637A644-B`, diag version `19`, 50 Variant + 4 trailer bytes, 25 Custom bytes).
- **Interactive Custom & Variant editor**: Tap any of the **40 Custom** or **172 Variant** setting cards to stage changes, search by keyword, filter to modified settings only, and view `GEN2` hardware/module advisories.
- **Safe segmented ISO-TP writes & restore**:
  - **Custom write (`3B B2`)**: Mandatory `.cuf` backup gate, staged diff confirmation, segmented ISO-TP TX (+ `ATCAF1` fallback), and automatic `21 B2` read-back verification.
  - **Variant write (`3B B0`)**: Mandatory `.kon` + `.cuf` backup gate, `85 02` DTC suppression/re-enable (`finally`-guarded), `27 01`/`27 02` SecurityAccess, live 4-byte trailer preservation, `11 01` ETACS reboot, post-reboot reconnect + read-back, and an automatic prompt to restore your `.cuf` Custom backup afterward.
  - **Safety gates**: Every write requires `0 RPM`, `0 km/h`, `11.5–15.5 V` battery voltage, live part-number and length verification, an automatic in-app snapshot backup, and one-tap **Restore backup (`.kon` / `.cuf`)** + **Clear ETACS trouble codes (`14 FF 00`)**.
- [Build, test and verification instructions](android/README.md). Earlier archived APK: [0.8.1 upload](https://github.com/Pnakotic/diamond-controller/blob/794b0be22a9f5b552523ece649feeec09b0de8d6/Diamond-Controller-0.8.1.apk) on `recover-081`.

## Research and comparison

- [ETACS field notes](docs/etacs.md) cover the adapter and engine checks, ETACS replies, workshop codes and validation checklist.
- [MMC ELM Reader compatibility](docs/mmc-elm-reader.md) documents the `GEN2` match, verified 0.256 Variant/Custom field map, protocol sequence, and hardware advisories.
- [MMCodingWriter 2.3 inspection](docs/mmcodingwriter.md) covers the built-in editor, the Enigma detection and the difference between variant (`.kon`) and custom (`.cuf`) files.
- [Decode and compare saved reports](tools/compare.html) locally. Open `tools/compare.html` with `tools/etacs.js` alongside it to decode all 40 Custom settings from a single report (or 50-char hex) or compare two reports. Run `node tools/etacs.test.cjs` to check the decoder and comparator with synthetic data.

Android's raw byte diff shows both 0-based and 1-based byte positions; the browser tool uses 0-based offsets after `61 B2`.

The [historical browser planner](planner/index.html) has the 0.3.0 simulation and reference tables. It runs separately.

## Safe field workflow

1. Run **Read ETACS Variant + Custom** with parking brake on, ignition ON, and engine off.
2. Tap **Save Variant backup (`.kon`)** and **Save Custom backup (`.cuf`)** and keep both files safe and out of Git.
3. Start with a **Custom-only** change (for example, `Auto fold mirror` → `Not Auto` at Custom `B3 &0xF0`), confirm the staged diff, write via `3B B2`, and verify read-back + physical vehicle behaviour.
4. For any **Variant** change, confirm both `.kon` and `.cuf` backups are saved first, expect ETACS to reboot (`11 01`), restore your `.cuf` Custom backup if reset, and check/clear ETACS DTCs afterward.

Keep vehicle identifiers, diagnostic logs, signing keys and configuration backups out of Git.

## Workshop references

The planner links to the 2012 ASX workshop manual hosted by JDMFSM. Mitsubishi describes these functions using M.U.T.-III diagnostic equipment.

- [ETACS customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM)
- [Data list](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM) and [diagnostic codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)
- [Mirror settings](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) and [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM)

## License & Disclaimer

Licensed under [`Apache-2.0-NC`](LICENSE-APACHE-2.0-NC) **and** [`MITNC-1.1`](LICENSE-MITNC-1.1) (`SPDX-License-Identifier: LicenseRef-Apache-2.0-NC AND LicenseRef-MITNC-1.1`; see [`LICENSE`](LICENSE)).

Diamond Controller is provided **as-is, without warranty of any kind**. Writing configuration bytes to vehicle ECUs carries risk; always keep verified `.kon` and `.cuf` backups and use at your own risk.
