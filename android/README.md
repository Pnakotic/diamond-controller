# Diamond Controller Android (`1.0.0`)

Diamond Controller is a standalone, zero-dependency Java Android app (`minSdk 23`, `targetSdk 35`, package `app.asx.adaptercheck`) that reads, decodes, backs up, edits, and safely writes ETACS **Variant** (172 fields) and **Custom** (40 fields) coding for the Mitsubishi `8637A640`–`8637A647` family over a Bluetooth Classic ELM327 adapter.

## Build and test

Use JDK 17 or 21 on Linux. From the repository root, run the JVM-only tests without any hardware:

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
