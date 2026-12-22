# Diamond Controller

Diamond Controller is an independent Android app and offline planner for the 2012 Mitsubishi ASX. It is not affiliated with or endorsed by Mitsubishi Motors. The first goal is to investigate how to disable automatic mirror folding while keeping the cabin switch usable.

**Current status** — The Android app checks a Bluetooth adapter. The planner works offline. Neither tool reads ETACS or changes vehicle settings. Testing with a physical adapter and ASX is pending.

## Explore the settings without a car

Download [the offline ETACS planner](planner/index.html) and open the HTML file in a browser with JavaScript enabled. It runs locally without a web server.

- Browse 28 customisation settings, 105 diagnostic entries (14 marked unused) and 56 fault codes.
- Choose preferences and open **My plan** to export a text checklist before closing the page.
- Review the preselected **Auto fold mirror → Not Auto** preference. This is a proposed change. The existing vehicle setting is unknown.

The reference covers multiple markets and equipment levels. A listed feature may be unavailable on a specific car. Mitsubishi data item numbers are display references, not OBD commands.

## Build the Android adapter checker

On Linux, install JDK 17 or 21, zip, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` to the SDK directory, then run

```sh
./android/build.sh
```

The script runs the simulated serial tests, builds `android/Diamond-Controller.apk` and verifies its test signature. See the [Android guide](android/README.md) for pairing, test instructions and signing details.

To run just the serial tests with a JDK, without the Android SDK, use

```sh
classes=$(mktemp -d)
javac -d "$classes" android/src/Probe.java android/test/ProbeTest.java
java -ea -cp "$classes" app.asx.adaptercheck.ProbeTest
```

## Next steps

1. Test the Bluetooth Classic serial connection with a paired adapter while parked. Inspect the reported identity and supported adapter queries.
2. Develop an offline Android demo with clearly labelled simulated data and saved preferences.
3. Verify model-specific diagnostic support before attempting any ETACS reads. An ELM version string alone cannot establish compatibility.
4. Require verified original settings, backup, recovery and read-back checks before offering any changes. Option or variant coding can reset customisations.

Keep vehicle identifiers, diagnostic logs, signing keys and configuration backups out of Git.

## Workshop references

The planner links to the 2012 ASX workshop manual hosted by JDMFSM. Mitsubishi describes these functions using M.U.T.-III diagnostic equipment.

- [ETACS customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM)
- [Data list](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM) and [diagnostic codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)
- [Mirror settings](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) and [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM)
