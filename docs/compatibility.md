# NFC compatibility

Emula runs on Android 15 (API 35) and later. The NFC service, controller and reader all affect whether the reader sees the selected UID. When an OEM interface is available, Emula uses it first. On supported devices it can also use Raw mode. An experimental Raw session on an uncatalogued device requires your approval for that firmware and a saved configuration for recovery.

## Device observations

| Device | Observation |
| --- | --- |
| Google Pixel 8 Pro | An external reader saw the selected UID on Android 17. |
| Samsung Galaxy A16 | OEM activation was confirmed on Android 16 QPR2 / One UI 8.5. |
| Samsung Galaxy S24+ SM-S926U1 (`e2quew`) | On One UI 8.0 (`S926U1UES4CZA1`, Android 16), both a smart door lock and a SOYAL MIFARE access-control reader accepted a four-byte UID in Raw mode using `MIFARE_ISO_DEP` (`ATQA 04 00`, controller `SAK 0x28`) after routing default, ISO-DEP and empty-AID listen traffic from `eSE` to `DH` via `NfcOemExtension` (an independent Android 16 reader reported `ATQA 04 00` with `SAK 0x20` and `SAK 0x08` in separate activation events). Saved `eSE` routing and NCI listen settings were restored and verified on Stop. |
| Samsung Galaxy S26 Ultra SM-S948U1 (`m3quew`) | On One UI 8.5 (`S948U1UES4AZG3_OYM4AZG3`, Android 16), both a smart door lock and a SOYAL MIFARE access-control reader accepted a four-byte UID on the Android OEM extension path (`emulateNfcTechnologyATag`, without Raw mode) using the `MIFARE-compatible` profile (`ATQA 04 00`, `SAK 0x28`, `RATS 0x40`) with automatic `SamsungHostRouting` switching default listen traffic from `eSE` to `DH`. Saved `eSE` routes were restored and verified on Stop. |
| OnePlus 15 CPH2747 | A reader confirmed the vendor path on the tested Android 16 build. Other OnePlus models and firmware need their own checks. |
| POCO X7 | An owner reported that UID emulation worked. |
| POCO F8 Ultra 25102PCBEG (`myron`) | On Xiaomi.eu 3.0.310.0 (Android 16), a reader accepted the four-byte UID activated with Emula 1.0.39’s experimental raw fallback. After Stop, the reader rejected the phone and MIFARE Classic Tool could read cards again. When HyperOS killed Emula, the card stayed active until the user reopened the app with NFC on. Emula then restored the saved settings automatically and verified them against the controller. [Reader test](https://github.com/ch3sh1re/Emula/issues/14) · [Startup recovery test](https://github.com/ch3sh1re/Emula/issues/14#issuecomment-7208369551) |
| Google Pixel Watch 3 | A Pixel 8 Pro read the selected four-byte UID with the Pixel Watch profile. On Android 17, a phone also read two cards started from the Wear OS tile. It saw the usual UID again after manual Stop and after the 10-second timer expired on the watch face. |
| Samsung Galaxy Watch9 SM-L355F | A user confirmed a four-byte UID with a reader on Android 17 using the OEM path. |
| Samsung Galaxy Watch8 SM-L320 (`fresh8bs`) | On Android 17 (`L320XXU2BZJ7`), a door lock accepted a four-byte UID on the Android OEM extension path (`emulateNfcTechnologyATag`) using the `MIFARE-compatible` profile (`ATQA 04 00`, `SAK 0x28`, `RATS 0x40`) with default `host` routing and read-only raw NCI probe returning `OK` (7 parameters). Stop restored cleanly. |
| Samsung Galaxy Watch SM-L705F | A reader accepted a four-byte UID in Raw mode on Android 16. The saved NFC settings and normal operation were restored after Stop. [Report #3](https://github.com/ch3sh1re/Emula/issues/3) |

The watch app selects a dedicated NFC-A profile on Google watches. Pixel Watch 5 reader behavior is still being checked. [Report #15](https://github.com/ch3sh1re/Emula/issues/15)

## Firmware limitations

The Xiaomi 13 Lite (`ziyi`) on HyperOS OS3.0.8.0.VLLEUXM (Android 15) has no working UID activation path identified for Emula. Its active NFC service returns success for raw commands without forwarding them to the controller. The Android NFC-A OEM method is absent. Emula recognizes the reviewed service by its APK hash and retries the normal checks if Xiaomi changes it. [Firmware](https://xmfirmwareupdater.com/hyperos/ziyi/stable/OS3.0.8.0.VLLEUXM/)

## Checking your device

Activate a saved card, keep Emula open and check the UID with an independent reader. Tap the active card again to stop, then check ordinary NFC operation. Emula can store 4-, 7- and 10-byte UIDs. A result for one UID length applies to that length on the tested firmware.

If activation or restoration fails, prepare a diagnostic in Emula. Include the app version, device, OS, reader model and what the reader observed. Review the report for card UIDs and personal information before sharing it.

On the Xiaomi garnet and diting experimental vendor paths, Stop requests firmware defaults. If you rely on custom NFC or transit settings, take this into account before enabling the trial.
