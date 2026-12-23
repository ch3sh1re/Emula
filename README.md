# Emula

Read, save, and emulate NFC-A card UIDs on compatible Android devices, without root.

Emula is free, with no ads, accounts, analytics, subscriptions, or cloud storage.
Cards stay on the device. Emula reproduces the UID and can request a specific NFC-A SAK.
Card memory, cryptographic keys, authentication and protected application data are not copied.

[Google Play](https://play.google.com/store/apps/details?id=dev.dunno.emula) ·
[Compatibility](docs/compatibility.md) · [Wear OS](wear/README.md) ·
[Changelog](CHANGELOG.md) · [GPLv3](LICENSE)

**Current sources** — Android phones 1.0.86 (106) and Wear OS 1.0.10 (10011). Find published APKs on [GitHub Releases](https://github.com/ch3sh1re/Emula/releases).

## Background

Emula began with wanting to use an Android phone instead of carrying a physical
NFC access card, without rooting the phone. The
[original announcement on r/NFC](https://www.reddit.com/r/NFC/comments/1wvof7a/i_built_emula_nfc_uid_emulation_app_on_android_15/)
describes how the project started and includes early compatibility reports and
feedback.

## Cards on your phone

- Read an NFC-A card or enter a 4-, 7- or 10-byte UID. **Read from card** shows
  ATQA and SAK when Android provides them. A four-byte UID beginning with
  `08` can change between scans. Scanning leaves the SAK setting unchanged.
- Save, edit and search cards locally. Close search, then hold and drag a card
  to move it. Pause near an edge to scroll. The first four cards are available
  as app shortcuts.
- Leave SAK blank for Auto or enter two hexadecimal digits. Manual SAK,
  including values imported from CSV, requires a compatible Android OEM or
  full Raw profile. Clear the field for UID-only modes and fixed profiles.
- Tap a card to activate it. Tap it again to stop and restore NFC.
- Start a card from a widget, shortcut or Quick Settings tile. Choose **Use in
  Quick Settings** from a card’s menu or long-press the tile to select a card.
  Using another card keeps your tile selection intact.
- Import and export named UIDs as CSV through Android's file picker or sharing.

### Auto-deactivation

Tap the timer icon next to Search. Enter **1–99 seconds** and save, or clear
the field to turn the timer off. The timer is off by default. It applies to
the next activation from the app, a widget, a shortcut or the Quick Settings
tile. The active card and notification show the countdown. You can stop early.

Some Raw modes need Emula on screen to restore NFC. For these modes, quick
actions open a small countdown window. Leave it open, or stay on the card list
when starting from the app. Sleep, locking the screen or leaving Emula can
delay restoration. Reopen Emula or tap **Deactivate** in the notification if
the card stays active.

### UID verification

If Android accepts an activation but the controller returns a different UID,
Emula may offer a UID-only Raw retry. If your reader already works, cancel
the retry. After a successful retry, Emula remembers approval for Auto SAK
cards on this firmware. Select **Turn off automatic UID retry** to ask again.
For these retries, stopping from the notification opens Emula to restore NFC.
If the settings changed unexpectedly, keep the recovery record and check
[device compatibility](docs/compatibility.md).

## Wear OS and languages

- Use the [standalone watch app](wear/README.md) or its tile. The tile has
  its own timer. [Galaxy Watch7](wear/README.md#galaxy-watch7) can use its
  NFC-A profile automatically. Other watches try the OEM interface first.
- Send saved cards over a direct encrypted Bluetooth connection. Tap the
  circular arrows on the watch, then choose **Send all cards to watch** on
  the phone. Cards keep their colors and matching UIDs keep their watch names.
  Both apps need Nearby devices access. See [card transfer](docs/watch-transfer.md).
- Prepare [watch diagnostics](docs/watch-diagnostics.md) and send them to
  your paired phone for review. Technical reports stay in English.
- Both apps follow the system language by default. Choose **Language** to set
  English, Russian, Ukrainian, French, German or Traditional Chinese separately
  on each device.

Reader compatibility varies by device, firmware and UID length. Check the
selected UID on an independent reader and verify ordinary NFC after Stop.

## Requirements and setup

- Android 15 / API 35 or newer.
- Compatible NFC hardware and firmware; see the [device notes](docs/compatibility.md).
- A one-time `WRITE_SECURE_SETTINGS` permission grant through ADB.

Install Emula, enable USB or wireless debugging, connect ADB, and run:

```sh
adb shell pm grant dev.dunno.emula android.permission.WRITE_SECURE_SETTINGS
```

The app detects the permission without a restart. For the debug phone build, use
`dev.dunno.emula.debug` instead. Wear OS installation and package names are described
in the [watch guide](wear/README.md).

Add or scan a card, save it, and tap it to activate. Tap the active card again to
stop. Switching cards replaces the active UID. Emula does not automatically
reactivate a card after process restart, reboot, or NFC being switched off.

Use Emula with cards and readers you own or are authorized to test. A system that
checks card authentication or data beyond the UID may not accept UID emulation.

## Build from source

Use JDK 17 and Android SDK Platform 36. Install the SDK packages requested by Gradle
if they are missing. Open the project in Android Studio, or set `ANDROID_HOME` to
your SDK directory and run the checked-in Gradle wrapper:

```sh
./gradlew --no-daemon --max-workers=2 :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant dev.dunno.emula.debug android.permission.WRITE_SECURE_SETTINGS
```

Debug builds need no private signing files. Additional modules:

```sh
./gradlew --no-daemon --max-workers=2 :wear:assembleDebug :wear-diagnostics:assembleDebug
```

The watch diagnostics app performs read-only checks and is separate from the
watch emulator. See [wear-diagnostics/README.md](wear-diagnostics/README.md).

To build your own signed release, copy `keystore.properties.example` to
`keystore.properties` and point it to your own keystore. The original signing key
and passwords are not part of this repository.

```sh
./gradlew :app:assembleRelease :app:bundleRelease
```

## Verification and contributions

```sh
./gradlew --no-daemon --max-workers=2 \
  :app:testDebugUnitTest :app:lintDebug :app:assembleDebug \
  :wear:testDebugUnitTest :wear:lintDebug :wear:assembleDebug \
  :wear-diagnostics:lintDebug :wear-diagnostics:assembleDebug
```

These checks do not prove hardware compatibility. NFC changes also require a
scoped physical-device check and external-reader evidence. See
[CONTRIBUTING.md](CONTRIBUTING.md) and the [code map](docs/code-map.md).

Report a problem through the repository's issue tracker or the app's NFC
diagnostics email action. Include the app version, model, firmware, activation
path, and reader behavior. Review reports before posting: they can contain card
UIDs and other device information. Nothing is sent automatically.

## Repository history

The initial public copy retained the dates and ordering of cleaned development
history. Later source refreshes are imported onto that public history without
merging private reports, build output, signing artifacts or internal task material.
The first retained snapshot is Emula 1.0.9, dated October 5, 2026.
See [HISTORY.md](HISTORY.md).

## License

Copyright (C) 2026 dunno.

Emula's original code is licensed under the GNU General Public License, version 3
only (`GPL-3.0-only`). See [LICENSE](LICENSE). Third-party components retain their
own licenses; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

The application privacy policy is available
[here](https://sites.google.com/view/emula-privacy-policy).
