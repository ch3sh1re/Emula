# Emula

Read, save and emulate NFC-A card UIDs without root on compatible Android 15+
phones and [Wear OS watches](wear/README.md).

[Google Play](https://play.google.com/store/apps/details?id=dev.dunno.emula) ·
[GitHub Releases](https://github.com/ch3sh1re/Emula/releases) ·
[Compatibility](docs/compatibility.md) · [Changelog](CHANGELOG.md)

This branch contains Phone 1.0.86 (106) and Wear OS 1.0.10 (10011).

Emula is free and stores cards locally, with no ads, accounts, analytics,
subscriptions or cloud storage. It cannot copy card memory, keys or
authentication data.

## Requirements and setup

1. Install Emula, enable NFC and connect to ADB over USB or Wi-Fi.
2. Run this command once per installation.

   ```sh
   adb shell pm grant dev.dunno.emula android.permission.WRITE_SECURE_SETTINGS
   ```

3. Choose **Read from card** or enter a 4-, 7- or 10-byte UID. Save the card.
4. Tap the card to activate it. Tap it again to stop and restore NFC.

Use only cards and readers you have permission to test.
[Verify the UID and NFC restoration](docs/compatibility.md#checking-your-device).
Readers that require authentication may reject the UID alone.

## Cards on your phone

- **Reorder** — Close search, then hold and drag a card. Pause near an edge
  to scroll. The first four cards become app shortcuts.
- **Quick Settings** — Choose **Use in Quick Settings** from a card’s menu or
  long-press the tile. Activating another card preserves your selection.
- **Scan** — Emula shows ATQA and SAK when available. A four-byte UID starting
  with `08` can change between scans. Scanning leaves your SAK setting intact.
- **SAK** — Leave blank for Auto. A manual value (two hex digits), including
  one imported from CSV, requires a compatible OEM or full Raw profile.
  Use Auto for UID-only modes and fixed profiles.
- **CSV** — Import or export named cards through Android’s file picker or sharing.

Switching cards replaces the active UID. Emula won’t automatically reactivate
a card after a process restart, reboot or NFC shutdown.

### Activate on lock

When available, choose **Activate on lock** from a card’s menu. Leave SAK
blank and Force Raw off. Lock the phone to activate the card and unlock to
restore NFC. Tap the card or use the notification to turn Auto off.

The beta option requires a compatible NFC service. Emula checks the original
settings before activation and verifies them again on unlock. Test both steps
with a reader before relying on Auto.

### Auto-deactivation

Tap the timer beside Search. Set **1–99 seconds** or clear the field for Off
(the default). The countdown starts with the next activation from the app,
widget, shortcut or tile. Tap the active card to stop early.

Some Raw modes need Emula on screen to restore NFC. Keep the card list or
small timer window open. Locking the phone or leaving Emula can delay Stop.
If the card stays active, reopen Emula or tap **Deactivate** in the notification.

### UID verification

If the controller returns a different UID, Emula may offer a UID-only Raw
retry. Cancel if your reader already works. A successful retry saves approval
for Auto SAK cards on this firmware. Choose **Turn off automatic UID retry**
to reset it. In this mode, **Deactivate** opens Emula to restore NFC.
If NFC settings change unexpectedly, keep the recovery record.

## Wear OS and languages

The [watch app and tile](wear/README.md#wear-os-tile) work independently of the
phone. Use Bluetooth to [send cards](docs/watch-transfer.md) or
[receive watch diagnostics](docs/watch-diagnostics.md).

Both apps follow the system language. **Language** lets you choose English,
Russian, Ukrainian, French, German or Traditional Chinese per device.
Diagnostic reports are in English.

## Build from source

Use JDK 17 and Android SDK Platform 36. Set `ANDROID_HOME` to your SDK directory.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant dev.dunno.emula.debug android.permission.WRITE_SECURE_SETTINGS
```

For a signed build, copy [keystore.properties.example](keystore.properties.example)
to `keystore.properties`, configure your own key and run
`./gradlew :app:assembleRelease :app:bundleRelease`.

[Local checks](CONTRIBUTING.md#local-checks) · [Code map](docs/code-map.md) ·
[Watch build](wear/README.md#build) · [Read-only watch probe](wear-diagnostics/README.md)

## Reporting problems

[Open an issue](https://github.com/ch3sh1re/Emula/issues) or email a report from
NFC diagnostics. Include the app version, device, firmware, activation path and
reader result. Review reports for card UIDs and device details before sharing.
Emula sends nothing automatically.

## License

Copyright (C) 2026 dunno. [GPL-3.0-only](LICENSE) ·
[Third-party notices](THIRD_PARTY_NOTICES.md) ·
[Privacy policy](https://sites.google.com/view/emula-privacy-policy)

[Original announcement on r/NFC](https://www.reddit.com/r/NFC/comments/1wvof7a/i_built_emula_nfc_uid_emulation_app_on_android_15/) ·
[Repository history](HISTORY.md)
