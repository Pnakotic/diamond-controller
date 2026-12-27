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

## What to verify on a test device (1.0.0 Phase 2)

1. **Offline editor check (no car needed)**: Tap **Inspect / edit saved file offline** and load your saved `.cuf` or `.kon` backup. Confirm tapping any setting card opens the option picker, highlights modified settings, and filters via search + **Show modified settings only**.
2. **Baseline read & backup**: Park with parking brake on, ignition ON, engine off, and healthy battery (`11.5–15.5 V`). Run **Read ETACS Variant + Custom** and export both **Save Variant backup (`.kon`)** and **Save Custom backup (`.cuf`)**.
3. **Custom write (`3B B2`)**: Stage a single Custom change (e.g. `Auto fold mirror` → `Not Auto`), tap **Write Custom changes to car**, verify the staged diff dialog, confirm read-back reports `Custom coding written and verified by read-back.`, and test both remote lock/unlock and the cabin mirror switch.
4. **Variant write (`3B B0`)**: Only write Variant changes after saving both `.kon` and `.cuf` backups. Verify ETACS reboots (`11 01`), comes back online, confirms post-reboot Variant read-back, and use the prompt to restore your `.cuf` Custom backup if ETACS reset Custom settings.
5. **Restore & DTC clear**: Verify **Restore backup (`.kon` / `.cuf`)** rejects corrupted CRC files and restores verified backups cleanly. Use **Clear ETACS trouble codes** (`14 FF 00`) if any transient communication DTC appeared during Variant coding. Keep vehicle reports, VINs, and `.kon`/`.cuf` backups private and out of Git.
