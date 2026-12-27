# Android 0.8.1 recovery

The [archived APK](https://github.com/Pnakotic/diamond-controller/blob/794b0be22a9f5b552523ece649feeec09b0de8d6/Diamond-Controller-0.8.1.apk) is the owner's original upload. The Java sources in this checkout are a reconstruction from the APK's DEX instructions, manifest, field reports and earlier Android sources. The original source archive, private signing key and original test suite were unavailable. Method bodies, UI details, error handling and tests were recreated. Behavioural equivalence and compilation remain unverified. No replacement APK was issued.

## Identify the archived file

| Property | Value |
| --- | --- |
| Package | `app.asx.adaptercheck` |
| Version | 0.8.1 (11) |
| Minimum / target API | 23 / 35 |
| File size | 41,446 bytes |
| APK SHA-256 | `d38adb8e352b02460ef86931b0f11d7cf873ce46167966776fdfbe1abe9ac544` |
| Signing certificate SHA-256 | `a16739269f993e943812339f7480dbfe25b892fffd4a74f86d2979b65ed9120b` |
| classes.dex SHA-256 | `93b33b4bddcfcbba5ce8c58dff99324724f7328412737050c00848be563406a2` |

The seven ZIP entry CRCs and the four manifest payload digests matched. The v2 and v3 signed content digests and RSA signatures checked against the embedded key. This establishes internal integrity. The certificate has no independent identity attestation. To check a downloaded copy, run these commands from its directory with Android Build Tools installed.

```sh
sha256sum Diamond-Controller-0.8.1.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs Diamond-Controller-0.8.1.apk
```

## Test and build the reconstruction

Use JDK 17 or 21 on Linux. From the repository root, run the JVM-only tests without any hardware.

```sh
./android/test.sh
```

The tests use in-memory streams and synthetic custom data. They check adapter prompts, errors, ISO-TP frame ordering, mode 03 code replies, stationary checks, profile matching, duplicate reads, unit conversion and comparison of saved reports. The separate browser comparator has its own tests in `node tools/etacs.test.cjs`.

For the APK, install zip, Android SDK Platform 35 and Build Tools 35.0.0. Set `ANDROID_HOME` to the SDK root and run `./android/build.sh`. The script runs the JVM tests, packages the native activity, signs a local test build at `android/Diamond-Controller.apk` and verifies that build's signature.

The build uses a temporary test key unless `ASX_TEST_KEY` points to a persistent local test keystore. Keep signing keys out of Git. A new key cannot update the original installation in place. Use a separate device or emulator and preserve the original installation and exported reports.

## What to verify on a test device (0.9.0 Phase 1)

1. Pair the Bluetooth Classic serial adapter in Android settings. Close competing apps. Check Nearby devices permission on Android 12 and later. Select the paired adapter and run **Check adapter only**. Connection banners should never become identity or voltage data.
2. **Offline inspection (no car needed)**: Tap **Inspect saved file (.kon / .cuf / .txt)** and load one of your saved 0.8.0/0.8.1 reports to confirm all 40 decoded Custom settings appear cleanly and can be filtered (e.g. search `mirror`).
3. While parked, check **Read snapshot**, **Start live** and **Read stored codes**. Live readings are sequential. Test Stop, timeout and app backgrounding. A missing reply must never be shown as zero faults. The 12–15 V warning is a screening aid.
4. For ETACS reads, set the parking brake, leave ignition ON and engine off. The check requires a CAN 11/500 response from `7E8`, advertised RPM and speed, and zero readings for both. **Identify ETACS** reads only the module and software IDs. **Read ETACS Variant + Custom** opens extended session `10 92`, confirms the `8637A640`–`8637A647` profile, compares duplicate Variant (`21 B0`) and Custom (`21 B2`) reads, checks ETACS DTCs (`18 00 FF 00`), and closes back to default session (`10 81`).
5. Save both **Variant backup (`.kon`)** and **Custom backup (`.cuf`)** plus a **text report**, then reload them via **Inspect saved file** or **Compare with saved file** to verify CRC-16 integrity and decoded fields. Keep vehicle reports, VINs, and `.kon`/`.cuf` backups private and out of Git.
6. The app attempts to restore adapter defaults (`ATD`) at a complete prompt. After cancellation or a lost connection, power-cycle the adapter before another session.
