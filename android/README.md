# Diamond Controller 0.3.0

A test build for Android 6 or later. The offline demo needs an up-to-date Android System WebView. The separate adapter screen checks an already paired Bluetooth Classic serial (SPP) adapter. The Bluetooth logo alone cannot distinguish Classic from BLE. No phone, dongle or vehicle was available for a hardware test.

## Offline preview

Start the app and tap **Run simulation** to replay a virtual adapter check. Try **Missing prompt** to see a timeout or **Low supply voltage** to review a voltage warning. **Show text report** provides a selectable copy labelled as a simulation. The fault guide uses manual input and sample codes. Tap **Mirror lab** to explore the Winter and Summer profiles. Bluetooth is unused on this screen. Under **My plan**, tap **Show plan to copy** and use Android’s text selection to copy your checklist. The preview loads the bundled planner with network and file access disabled. There is no JavaScript bridge to Bluetooth.

## Run the check

1. Park safely with the engine off. Plug in your adapter and press its power button if needed. Check for the PWR light. The adapter only needs power for this test.
2. Pair your adapter in Android Bluetooth settings using its own pairing instructions. Close other diagnostic apps that might hold the connection.
3. Open Diamond Controller and tap **Open Bluetooth adapter checker**. On Android 12 or later grant Nearby devices access. Select only your OBD adapter, tap Check adapter and keep the app open. The entire session has a 20-second deadline.
4. Review the results before copying. The app omits the Bluetooth address and device name from copied results. The adapter can provide a custom description. Remove anything personal before sharing. Unplug the adapter after the test.

If the adapter does not appear, tell us the Bluetooth name and whether it appears only inside a particular OBD app. BLE-only adapters need a different connection. A failed Classic connection alone doesn't establish the cause. A question mark usually means that query was unrecognized.

## What it checks

The serial output is limited to ATI (reported ID), AT@1 (description), ATDP (protocol setting) and ATRV (adapter supply voltage), each terminated by a single carriage return. The app stops on a missing prompt, invalid framing or disconnection. It sends no diagnostic requests to vehicle modules, reads no VIN, changes no settings and has no network permission. The Copy results button places the displayed report on the system clipboard.

Voltage warnings below 12.0 V or above 15.0 V are prompts to check the reading independently. Battery condition cannot be inferred from this reading alone. The reported version is self-declared. AUTO or a protocol name does not demonstrate communication with the car. This app cannot determine whether the dongle supports Mitsubishi ETACS customisation. It cannot change the mirrors.

The 2012 ASX workshop manual lists "Auto fold mirror" and "Not Auto" under M.U.T.-III ETACS customisation. A Mitsubishi workshop can check that option for the specific car. Record the original setting before making a change.

## Build from source

This project uses plain Java and the Android SDK, with no external runtime dependencies. On Linux, provide JDK 17 or 21, zip, Android platform 35 and Android build-tools 35.0.0. Set ANDROID_HOME and run ./build.sh from the android directory with the sibling planner directory present. The script runs simulated serial tests, compiles the APK and verifies its test signature. BT and PLATFORM can override the build-tools directory and android.jar path.

The script generates a temporary test signing key by default. Set ASX_TEST_KEY to a private local test keystore path for repeat builds. Do not use a production key. Android requires uninstalling an earlier build if the signing key changes. The supplied APK is self-signed for testing.
