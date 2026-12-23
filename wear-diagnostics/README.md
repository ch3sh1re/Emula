# Emula Watch Probe

This standalone app checks NFC on Wear OS 5.1 (Android 15, API 35) and later.
It reads settings without activating cards, pausing polling or changing NFC.
API availability alone cannot confirm emulation support.

## Install

Use JDK 17 and Android SDK Platform 36. Pair the watch over wireless ADB
and replace `WATCH_SERIAL` with its entry from `adb devices`.

```sh
./gradlew :wear-diagnostics:lintDebug :wear-diagnostics:assembleDebug
adb -s WATCH_SERIAL install -r wear-diagnostics/build/outputs/apk/debug/wear-diagnostics-debug.apk
adb -s WATCH_SERIAL shell pm grant dev.dunno.emula.watchprobe android.permission.WRITE_SECURE_SETTINGS
adb -s WATCH_SERIAL shell am start -n dev.dunno.emula.watchprobe/dev.dunno.emula.WatchDiagnosticsActivity
```

## Collect a report

1. Tap **Check APIs** to refresh firmware, permissions and NFC capabilities.
2. Tap **Read NFC settings** to run `GET_CONFIG` for `0x30`, `0x31`, `0x32`,
   `0x33`, `0x58`, `0x59` and `0x85`. The report includes transport and controller status.
3. Save the latest report to your computer.

   ```sh
   adb -s WATCH_SERIAL exec-out run-as dev.dunno.emula.watchprobe cat files/nfc-diagnostics.txt > watch-nfc.txt
   ```

Reports may contain the current UID and firmware fingerprint. Review them
before sharing. The app sends nothing automatically. Debug logs use the `Emula` tag.
