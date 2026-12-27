# Diamond Controller

Diamond Controller is an independent, read-only Android diagnostic app for a 2012 Mitsubishi ASX. It is unaffiliated with Mitsubishi Motors. The research goal is to stop automatic mirror folding while keeping the cabin switch usable. **The mirror field is still undecoded.** There is no coding, fault clearing or mirror control command in the app.

## Android 0.8.1

- [Original APK uploaded by the owner](https://github.com/Pnakotic/diamond-controller/blob/794b0be22a9f5b552523ece649feeec09b0de8d6/Diamond-Controller-0.8.1.apk) · 41,446 bytes. Sign in to this private repository and select **Download raw file**. This link is pinned to the original upload on `recover-081`.
- [Reconstructed Java source](android/src) and [build, test and verification instructions](android/README.md). The original source ZIP was unavailable. The reconstruction uses the uploaded APK, the earlier Java source and the field reports. Its Android build and JVM tests still need verification. Keep the original APK for comparison.

The app connects to a paired Bluetooth Classic serial adapter. It checks the adapter, reads advertised engine data, shows sequential live readings, checks stored emissions codes, identifies the ETACS candidate and reads custom data for the matched profile. Reports can be copied, saved and compared locally. No simulator is packaged in this build.

## Research and comparison

**The owner observed folding when locking the car.** Two sessions with builds 0.8.0 and 0.8.1 returned the same 25 ETACS customisation bytes on module `8637A644`, software `8637A644-B`, diagnostic version 19. MMC ELM Reader groups both identifiers under `GEN2`. That narrows the search for the mirror field. No vehicle changes were made.

- [ETACS field notes](docs/etacs.md) cover the adapter and engine checks, ETACS replies, workshop codes and evidence needed to identify the mirror setting.
- [MMC ELM Reader compatibility](docs/mmc-elm-reader.md) explains the `GEN2` match, lists the relevant APK assets and shows how to check the profile offline.
- [MMCodingWriter 2.3 inspection](docs/mmcodingwriter.md) covers the built-in editor, the Enigma detection and the difference between variant and custom files.
- [Compare two saved reports](tools/compare.html) locally. Download the repository and open `tools/compare.html` with `tools/etacs.js` alongside it. Use complete English reports from the same vehicle. Run `node tools/etacs.test.cjs` to check the comparison logic with synthetic data.

Android labels the first payload byte as byte 1. The browser comparison uses offset 0 for that same byte. Both exclude the two-byte `61 B2` prefix.

The [historical browser planner](planner/index.html) has the 0.3.0 simulation and reference tables. It runs separately. The [previous Android source](https://github.com/Pnakotic/diamond-controller/tree/6ca883e49c005d8b8647eee0eeb618c19a414c61/android) remains available in Git history.

## Next steps

1. Run the JVM tests and APK build. Compare the reconstruction with the archived APK before using a new build on a vehicle.
2. Look for an explicit [GEN2 mirror field definition](docs/mmc-elm-reader.md#what-to-look-for-next) and compare independently labelled mirror settings on the same ETACS profile. The [validation plan](docs/etacs.md#how-to-establish-a-mirror-mapping) explains what would establish a candidate mapping.
3. Require verified original settings, backup, recovery and read-back checks before offering any changes. Option or variant coding can reset customisations.

Keep vehicle identifiers, diagnostic logs, signing keys and configuration backups out of Git.

## Workshop references

The planner links to the 2012 ASX workshop manual hosted by JDMFSM. Mitsubishi describes these functions using M.U.T.-III diagnostic equipment.

- [ETACS customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM)
- [Data list](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM) and [diagnostic codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)
- [Mirror settings](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) and [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM)
