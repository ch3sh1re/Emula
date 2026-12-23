# Emula for Wear OS

Emula stores NFC-A card UIDs on the watch and can emulate them on compatible watches running Android 15 (API 35) or later. The watch app runs on its own. A paired phone can send cards and receive diagnostics. [Compatibility](../docs/compatibility.md)

## Setup

Install the Wear OS build on the watch and enable NFC. Open **Settings → Setup** in Emula. For wireless ADB, enable Developer options on the watch first. On a Pixel Watch, open **Settings → System → About → Versions** and tap **Build number** seven times. In Developer options, enable wireless debugging and pair your computer with the watch.

With ADB connected to the watch, grant the release app its one-time permission.

```sh
adb shell pm grant dev.dunno.emula android.permission.WRITE_SECURE_SETTINGS
```

The debug build uses the separate package `dev.dunno.emula.watchtest`. Grant that package the permission when testing a debug build. Each installation keeps its own cards. Stop an active card before switching between installations.

## Using cards

- Tap **+** to add a card. Enter a 4-, 7- or 10-byte UID. Card scanning also requires the watch's NFC reader capability.
- Tap the **circular arrows** to receive cards. On the paired phone, choose **Send all cards to watch** and select the watch. Keep both apps open and allow Nearby devices. Phone 1.0.40 can also send card colors. [Card transfer](../docs/watch-transfer.md)
- Tap a card to activate it. An outline marks the active card. Tap it again to stop and restore NFC. Keep the screen awake when checking the UID with a reader.
- Hold a card to edit it. To delete, swipe the card left until you feel a vibration, then release and confirm. A shorter swipe returns the card to its original position.
- Open the **gear** for Setup and Diagnostics. If activation fails, prepare a report on the watch and send it to the paired phone for review. [Watch diagnostics](../docs/watch-diagnostics.md)

## Samsung watches

When you return to the card list, Emula checks untimed cards started through
the Android OEM interface, including cards started from the tile. If the
settings changed or the check fails, Emula stops that session. If restoration
fails, the card stays deselected and you can retry **Restore NFC**.

## Galaxy Watch7

The app and tile automatically use a profile based on [xangin’s Watch7 experiment](https://github.com/ch3sh1re/Emula/issues/25) when raw NFC and background polling control are available. After the usual one-time ADB setup, tap a card to start. Neither the Watch7 profile nor its automatic retry asks for another confirmation.

The selected card supplies the full 4-, 7- or 10-byte UID, even if the watch starts with a different UID length or an empty field. Emula saves the original settings, checks the controller after activation and restores the saved values on Stop.

If the controller rejects the full snapshot request, returns an incomplete snapshot, rejects activation or reports different settings after activation, Emula can try the previous Raw mode once. It first verifies recovery after any write and saves a fresh copy of the six settings that Raw can change. The original tile timer still applies. Diagnostics show the reason for the retry.

A timeout, a storage error or an unverified recovery stops activation. If recovery is pending, use **Restore NFC** before using other NFC apps.

The watch cannot tell whether a reader accepted the card. Check the transmitted UID with an independent reader. Changing UID length while preserving the other NFC-A settings still needs device testing.

## Wear OS tile

Add **Emula → Emula cards** to the watch’s tile carousel. Tap **Next** to choose a saved card. Tap the colored card to start, then tap it again to stop. A light outline marks the active card. The tile and the watch app control the same active card. Watches that require foreground NFC control or first-time experimental consent will direct you to Emula.

Successful taps give a short vibration when touch feedback is enabled on the watch. Once the timer stops an active card and restores NFC, the watch gives one light tick, even from the watch face. The tick uses the watch’s timer vibration settings and stays silent when touch feedback is off or Do Not Disturb is on.

The timer is off by default. Tap the timer button to cycle through 3, 5, 10 and 30 seconds and back to off. This setting applies when you start a card from that tile. You can return to the watch face or stop early. Android schedules the stop independently of tile refreshes. If Wear OS suspends or kills Emula, it can delay the backup alarm. A failed restore can be retried from Emula.

## Build

Use JDK 17 and Android SDK Platform 36.

```sh
./gradlew :wear:assembleDebug :wear:testDebugUnitTest :wear:lintDebug
adb install -r wear/build/outputs/apk/debug/wear-debug.apk
adb shell pm grant dev.dunno.emula.watchtest android.permission.WRITE_SECURE_SETTINGS
```
