# Diamond Controller

Diamond Controller is an independent Android app and offline planner for the 2012 Mitsubishi ASX. It is not affiliated with or endorsed by Mitsubishi Motors. The first goal is to investigate how to disable automatic mirror folding while keeping the cabin switch usable.

**Current status** — Version 0.3.0 includes a virtual serial adapter, fault-code guide and mirror simulator. A separate Android screen checks a paired Bluetooth Classic adapter. Neither tool reads ETACS or changes vehicle settings. Testing with a physical adapter and ASX is pending.

## Try diagnostics without a car

Open [the standalone HTML demo](planner/index.html) locally in a current browser or launch the Android app.

1. Choose **Normal replies** and tap **Run simulation**. Review the four adapter responses and their interpretation.
2. Select **Missing prompt**. The first two replies remain visible. The check stops at ATDP and skips ATRV. Use **Show text report** to inspect the result.
3. Try **Supply & CAN** under **ETACS fault guide**. This example combines B210A with U0100. You can also enter codes from an existing scan, separated by spaces or commas. Unknown codes stay unidentified.

The code definitions come from the ASX workshop reference. Troubleshooting hints are general suggestions. Sample codes are independent of adapter readings. The app cannot scan or clear stored vehicle faults.

### What the simulation covers

- `VirtualAdapter.java` responds to serial requests in memory, modelling the stream behind a Bluetooth Classic serial connection. It supports normal, low and high voltage, unknown identity, unsupported description, malformed voltage, missing prompt, disconnect and corrupt data scenarios.
- `Probe.java` runs the same queries and diagnostic checks on both virtual streams and a real paired adapter. It checks prompt framing and classifies the results. Readings below 12.0 V or above 15.0 V trigger screening messages. These are illustrative limits chosen for the app, not Mitsubishi service thresholds.
- `Simulation.java` runs the scenarios at Android demo startup. The standalone HTML embeds the same results generated on the JVM. Both interfaces replay a selected case in short steps. A timeout is injected immediately on the virtual stream. Radio behaviour, pairing, OS permissions, real delays and vehicle communication require separate hardware tests.

## Explore the settings without a car

Select **Mirror lab** in the app or standalone demo.

1. Select **Winter** and tap **Lock**. Both simulated mirrors stay open. Try **Cabin switch** to fold them.
2. Select **Summer** and try **Lock** and **Unlock**. Switching profiles resets the simulated car to unlocked with mirrors open.
3. Try the ignition and speed modes. For the speed test, fold first, then simulate 30 km/h. This is the workshop test speed. The actual trigger threshold on a specific vehicle may vary.
4. Choose **Compare** to see differing preferences. Only the automatic mirror mode controls the illustration. All other settings are for planning.

Both profiles are editable examples. Changes save locally when browser storage is available. The app and browser have independent storage. Clearing app or browser data can remove profiles. The model assumes powered mirrors and a working cabin switch. It does not simulate obstructions, power timing, manual overrides or special remote sequences.

- Browse 28 customisation settings, 105 diagnostic entries (14 marked unused) and 56 fault codes.
- Choose preferences and open **My plan** to export a text checklist before closing the page.
- Review the preselected **Auto fold mirror → Not Auto** preference. This is a proposed change. The existing vehicle setting is unknown.

The reference covers multiple markets and equipment levels. A listed feature may be unavailable on a specific car. Mitsubishi data item numbers are display references, not OBD commands.

## Build the Android preview

On Linux, install JDK 17 or 21, zip, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` to the SDK directory, then run

```sh
./android/build.sh
```

The script runs the simulated serial tests, builds `android/Diamond-Controller.apk` and verifies its test signature. See the [Android guide](android/README.md) for pairing, test instructions and signing details.

To run just the serial tests with a JDK, without the Android SDK, use

```sh
./android/test.sh
```

The test also checks that the standalone serial cases match the Java implementation. Run `./android/test.sh --update` after intentional case changes and review the generated changes in `planner/index.html`.

## Browser test

With Node.js, Playwright and its Chromium browser installed, run `node planner/test.cjs`. Set `CHROMIUM` to a system Chromium path if needed. The test serves the bundled page through a local Playwright route. It checks all nine adapter scenarios, cancellation, code lookup, all four mirror modes, profile persistence, comparison, layout, reference searches and export. It does not exercise the native Android activity.

## Next steps

1. Test the Bluetooth Classic serial connection with a paired adapter while parked. Inspect the reported identity and supported adapter queries.
2. Compare the simulated mirror behaviours with actual vehicle behaviour while parked.
3. Verify model-specific diagnostic support before attempting any ETACS reads. An ELM version string alone cannot establish compatibility.
4. Require verified original settings, backup, recovery and read-back checks before offering any changes. Option or variant coding can reset customisations.

Keep vehicle identifiers, diagnostic logs, signing keys and configuration backups out of Git.

## Workshop references

The planner links to the 2012 ASX workshop manual hosted by JDMFSM. Mitsubishi describes these functions using M.U.T.-III diagnostic equipment.

- [ETACS customisation table](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500250151600ENG.HTM)
- [Data list](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500130051600ENG.HTM) and [diagnostic codes](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/54/html/M154500110132200ENG.HTM)
- [Mirror settings](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/51/html/M151102740179300ENG.HTM) and [coding precautions](https://www.jdmfsm.info/Auto/Japan/Mitsubishi/ASX/GA%20ASX%20RVR%20Outlander%20Sport%20%282011-2022%29/2012%20ASX%20GA%20Service%20Manual/SEARCH/2012/00/html/M100101500178100ENG.HTM)
