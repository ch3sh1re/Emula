# Emula for Wear OS

Save and emulate NFC-A card UIDs on a [compatible watch](../docs/compatibility.md) running Android 15 (API 35) or later. A phone is optional.

## Setup

1. Install Emula, enable NFC and open **Settings → Setup**.
2. Enable wireless debugging in Developer options and pair the watch with your computer. On Pixel Watch, unlock Developer options first by tapping **Build number** seven times under **Settings → System → About → Versions**.
3. With ADB connected to the watch, grant the release app permission once.

   ```sh
   adb shell pm grant dev.dunno.emula android.permission.WRITE_SECURE_SETTINGS
   ```

## Using cards

- Tap **+** and enter a 4-, 7- or 10-byte UID. Scanning requires NFC reader support.
- To [receive cards](../docs/watch-transfer.md), tap the circular arrows, then **Send all cards to watch** on your phone. Allow Nearby devices and keep both apps open.
- Tap a card to start. An outline marks the active card. Keep the screen awake while checking the UID with a reader. Tap again to stop and restore NFC.
- Open **Settings → Card size** to switch between **Compact** (default) and **Large**.
- Hold a card to edit its name, UID, SAK or color. Colors you choose on the watch survive repeat transfers from your phone.
- Leave SAK empty for **Auto**. A manual SAK requires Raw mode or the Watch7 profile. To delete, swipe left until the watch vibrates, release and confirm.
- Back from the list stops a card started in that window. Returning to the watch face keeps it active. If you allow notifications, use **Deactivate** or open Emula when prompted to finish restoring NFC.
- To [send a report to your phone](../docs/watch-diagnostics.md), open **Settings → Diagnostics**.

## Wear OS tile

Add **Emula → Emula cards**. Tap **Next** to select a card. Tap the colored card to start or stop it. The tile and app share one active card. Open Emula when prompted.

Tap the timer to cycle through **Off** (default), **3**, **5**, **10** and **30 seconds**. It applies only to cards started from the tile. Opening Emula and going back leaves the tile timer running. Wear OS may delay Stop if it suspends Emula.

With touch feedback enabled, successful taps vibrate briefly. A light tick confirms timed restoration unless timer or Do Not Disturb settings silence it.

## Samsung watches

When you return to the list, Emula checks untimed Android OEM sessions, including cards started from the tile. If the check fails or settings changed, Emula stops the session. If recovery fails, use **Restore NFC** before using other NFC apps.

### Galaxy Watch7

When the watch supports Raw NFC and background polling control, Emula automatically uses a profile based on [xangin’s Watch7 experiment](https://github.com/ch3sh1re/Emula/issues/25). It saves the original settings, applies the card’s full UID and checks the result. Switching UID lengths still needs device testing.

If the watch rejects the snapshot request or activation, or returns incomplete or mismatched settings, Emula can retry once in Raw mode. It verifies recovery after any write, takes a fresh snapshot and keeps the original timer deadline. Timeouts, storage errors or unverified recovery stop activation. Diagnostics explain the retry.

## Build

Use JDK 17 and Android SDK Platform 36. Debug and release builds store cards separately. Stop the active card before switching builds.

```sh
./gradlew :wear:assembleDebug :wear:testDebugUnitTest :wear:lintDebug
adb install -r wear/build/outputs/apk/debug/wear-debug.apk
adb shell pm grant dev.dunno.emula.watchtest android.permission.WRITE_SECURE_SETTINGS
```
